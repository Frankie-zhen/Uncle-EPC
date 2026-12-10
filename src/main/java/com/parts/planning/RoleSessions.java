package com.parts.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("!h5 & !h5-owner")
class RoleSessions {
    private static final Logger LOG = LoggerFactory.getLogger(RoleSessions.class);
    static final String COOKIE = "planning_network_role";
    static final int SESSION_SECONDS = 28_800;
    static final Map<String, String> BUILTIN = Map.of("admin", "系统管理员", "superuser", "超级用户",
            "planning", "计划-工程师", "planning-sup", "计划-主管", "TS", "技术-工程师",
            "TS-sup", "技术-主管", "CS", "服务", "ad", "助理", "mgr", "管理者");
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private final JdbcTemplate loginAudit;
    private final ThreadPoolExecutor auditWriter = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2_000), task -> Thread.ofPlatform().name("planning-login-audit").daemon().unstarted(task));
    private final Path file;
    private final URI publicOrigin;
    private final JsonNode catalog;
    private final byte[] secret = Http.bytes(32);
    private final Clock clock = Clock.systemUTC();
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<String, Failure> failures = new LinkedHashMap<>();

    RoleSessions(ObjectMapper json, JdbcTemplate jdbc,
            @Value("${planning.roles-file}") String file,
            @Value("${PLANNING_PUBLIC_ORIGIN:}") String origin) throws IOException {
        this.json = json;
        this.jdbc = jdbc;
        this.loginAudit = new JdbcTemplate(java.util.Objects.requireNonNull(jdbc.getDataSource()));
        this.loginAudit.setQueryTimeout(2);
        this.file = file.isBlank() ? null : Path.of(file);
        this.publicOrigin = origin.isBlank() ? null : URI.create(origin);
        if (publicOrigin != null && (!"https".equals(publicOrigin.getScheme()) || publicOrigin.getHost() == null
                || publicOrigin.getUserInfo() != null || !origin.equals("https://" + publicOrigin.getRawAuthority()))) {
            throw new IllegalArgumentException("PLANNING_PUBLIC_ORIGIN 必须是 HTTPS 来源地址");
        }
        try (var input = new ClassPathResource("role-catalog.json").getInputStream()) {
            catalog = json.readTree(input);
        }
    }

    record Access(String username, String group, String label, JsonNode policy, String token,
                  String newCookie, boolean preview) {
        boolean admin() { return group.equals("admin"); }
        boolean manager() { return !preview && (admin() || group.equals("superuser")); }

        boolean allows(String page, String tab, String operation) {
            if (admin()) {
                return true;
            }
            if (!has(policy.path(page), "read") || !has(policy.path(tab), "read")) {
                return false;
            }
            if (operation.equals("read")) {
                return true;
            }
            if (operation.equals("export")) {
            return action(page, operation) && action(tab, operation);
        }
        if (!has(policy.path(page), "write") || !has(policy.path(tab), "write")) {
                return false;
            }
            return action(page, operation) && action(tab, operation);
        }

        private boolean action(String key, String operation) {
            JsonNode grant = policy.path(key + "::" + operation);
            return grant.isMissingNode() || has(grant, "write");
        }
    }

    private record Session(String username, String preview, long expires) {}
    private record Failure(int count, long until, long expires) {}

    boolean directLocal(HttpServletRequest request) {
        return request.getRemoteAddr().equals("127.0.0.1") && !forwarded(request)
                && !"cross-site".equals(request.getHeader("Sec-Fetch-Site"));
    }

    static boolean hasProxyHeader(HttpServletRequest request) {
        return request.getHeader("X-Forwarded-Proto") != null
                || request.getHeader("X-Forwarded-For") != null
                || request.getHeader("X-Forwarded-Host") != null
                || request.getHeader("X-Real-IP") != null
                || request.getHeader("Forwarded") != null;
    }

    private boolean forwarded(HttpServletRequest request) {
        return request.getRemoteAddr().equals("127.0.0.1") && hasProxyHeader(request);
    }

    boolean secure(HttpServletRequest request) {
        return forwarded(request) && publicOrigin != null
                && "https".equals(request.getHeader("X-Forwarded-Proto"))
                && publicOrigin.getRawAuthority().equals(request.getHeader("X-Forwarded-Host"));
    }

    String origin(HttpServletRequest request) {
        String host = request.getHeader("Host");
        if (!("127.0.0.1:" + request.getLocalPort()).equals(host)) {
            throw new ResponseStatusException(FORBIDDEN, "请从本地地址刷新页面后操作");
        }
        if (forwarded(request) && !secure(request)) {
            throw new ResponseStatusException(FORBIDDEN, "请求来源无效");
        }
        return secure(request) ? publicOrigin.toString() : "http://" + host;
    }

    void verifyOrigin(HttpServletRequest request) {
        if (!origin(request).equals(request.getHeader("Origin"))) {
            throw new ResponseStatusException(FORBIDDEN, "请求来源无效");
        }
    }

    boolean configured() {
        return file != null && Files.isRegularFile(file);
    }

    JsonNode config() throws IOException {
        if (!configured()) {
            throw new ResponseStatusException(FORBIDDEN, "未配置角色权限");
        }
        var config = json.readTree(file.toFile());
        if (config == null || !config.path("users").isObject()) {
            throw new IllegalStateException("网络版角色配置格式无效");
        }
        return config;
    }

    synchronized Access access(HttpServletRequest request) throws IOException {
        origin(request);
        var config = config();
        var cookie = Http.cookie(request, COOKIE);
        long now = clock.instant().getEpochSecond();
        sessions.values().removeIf(item -> item.expires() <= now);
        var session = sessions.get(cookie);
        if (session == null) {
            return null;
        }
        String group = group(config, session.username());
        if (!valid(config, request, session.username(), group)) {
            return null;
        }
        if (!session.preview().isEmpty()) {
            group = session.preview();
            if (!active(config, group)) {
                return null;
            }
        }
        var policy = policy(config, group);
        if (!session.preview().isEmpty() && group(config, session.username()).equals("superuser")) {
            policy = restrict(policy, policy(config, "superuser"));
        }
        return new Access(session.username(), group, label(config, group), policy,
                cookie.isEmpty() ? "" : signed(cookie), "", !session.preview().isEmpty());
    }

    synchronized String login(HttpServletRequest request, JsonNode data) throws IOException {
        verifyOrigin(request);
        JsonNode config = config();
        String user = data.path("username").asText("");
        var password = data.path("password");
        var account = config.path("users").path(user);
        String group = group(config, user);
        String key = "user:" + user.substring(0, Math.min(128, user.length()));
        String client = "ip:" + client(request);
        long now = clock.instant().getEpochSecond();
        int delay = (int) Math.max(0, Math.max(until(key), until(client)) - now);
        if (delay > 0) {
            throw new ResponseStatusException(TOO_MANY_REQUESTS, "登录尝试过多，请稍后重试");
        }
        boolean localAdmin = "admin".equals(user) && directLocal(request);
        boolean accepted = valid(config, request, user, group)
                && (localAdmin || (password.isTextual() && matches(password.asText(), account)));
        if (!accepted) {
            fail(key, now, 5);
            fail(client, now, 30);
            audit(request, user, account, "failure", "登录失败");
            throw new ResponseStatusException(UNAUTHORIZED, "账号或密码无效。admin 请从主机进入。");
        }
        failures.remove(key);
        sessions.remove(Http.cookie(request, COOKIE));
        audit(request, user, account, "success", "登录成功");
        return create(user, "", now + SESSION_SECONDS);
    }

    synchronized String issueLocalAdmin(HttpServletRequest request) throws IOException {
        verifyOrigin(request);
        if (!directLocal(request)) {
            throw new ResponseStatusException(FORBIDDEN, "请从本地地址操作");
        }
        JsonNode config = config();
        if (!valid(config, request, "admin", group(config, "admin"))) {
            throw new ResponseStatusException(FORBIDDEN, "主机管理员未启用");
        }
        sessions.remove(Http.cookie(request, COOKIE));
        audit(request, "admin", config.path("users").path("admin"), "success", "主机管理员入口");
        return create("admin", "", clock.instant().getEpochSecond() + SESSION_SECONDS);
    }

    synchronized void logout(HttpServletRequest request) throws IOException {
        verifyOrigin(request);
        var session = sessions.remove(Http.cookie(request, COOKIE));
        if (session != null) {
            audit(request, session.username(), config().path("users").path(session.username()), "logout", "退出登录");
        }
    }

    synchronized String preview(HttpServletRequest request, Access access, String group) throws IOException {
        verifyOrigin(request);
        JsonNode config = config();
        if (!access.manager() || (rocky() && !access.admin()) || group.equals("admin") || group.equals("superuser") || !active(config, group)) {
            throw new ResponseStatusException(FORBIDDEN, "请选择已启用的业务权限组");
        }
        sessions.remove(Http.cookie(request, COOKIE));
        return create(access.username(), group, clock.instant().getEpochSecond() + SESSION_SECONDS);
    }

    synchronized String endPreview(HttpServletRequest request, Access access) {
        verifyOrigin(request);
        var current = sessions.get(Http.cookie(request, COOKIE));
        if (!access.preview() || current == null) {
            throw new ResponseStatusException(FORBIDDEN, "无权访问");
        }
        sessions.remove(Http.cookie(request, COOKIE));
        return create(access.username(), "", current.expires());
    }

    private boolean valid(JsonNode config, HttpServletRequest request, String user, String group) {
        if (group.isEmpty() || !active(config, group)) {
            return false;
        }
        if (user.equals("admin")) {
            return group.equals("admin") && directLocal(request);
        }
        var account = config.path("users").path(user);
        return !group.equals("admin") && account.isObject() && !account.path("locked").asBoolean();
    }

    private static boolean passwordConfigured(JsonNode account) {
        return account.path("salt").asText().matches("[a-fA-F0-9]{32}")
                && account.path("hash").asText().matches("[a-fA-F0-9]{64}");
    }

    private static boolean matches(String password, JsonNode account) {
        if (password.isEmpty() || password.codePointCount(0, password.length()) > 128
                || !account.path("salt").asText().matches("[a-fA-F0-9]{32}")
                || !account.path("hash").asText().matches("[a-fA-F0-9]{64}")) {
            return false;
        }
        return Http.same(passwordHash(password, account.path("salt").asText()), account.path("hash").asText());
    }

    private static String passwordHash(String password, String salt) {
        var spec = new PBEKeySpec(password.toCharArray(), HexFormat.of().parseHex(salt), 600_000, 256);
        try {
            var digest = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Http.hex(digest);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        } finally {
            spec.clearPassword();
        }
    }

    private String create(String user, String group, long expires) {
        String token = Http.token();
        sessions.put(token, new Session(user, group, expires));
        while (sessions.size() > 4096) {
            sessions.remove(sessions.keySet().iterator().next());
        }
        return token;
    }

    private String signed(String raw) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Http.hex(mac.doFinal(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void fail(String key, long now, int threshold) {
        Failure previous = failures.remove(key);
        int count = previous != null && previous.expires() > now ? previous.count() + 1 : 1;
        long backoff = count >= threshold ? Math.min(300, 1L << Math.min(9, count - threshold + 1)) : 0;
        failures.put(key, new Failure(count, now + backoff, now + 900));
        while (failures.size() > 4096) {
            failures.remove(failures.keySet().iterator().next());
        }
    }

    private long until(String key) {
        var failure = failures.get(key);
        return failure == null ? 0 : failure.until();
    }

    String client(HttpServletRequest request) {
        var real = request.getHeader("X-Real-IP");
        if (secure(request) && real != null && real.length() <= 45 && real.matches("[0-9a-fA-F:.]+")) {
            return real;
        }
        return request.getRemoteAddr();
    }

    private void audit(HttpServletRequest request, String user, JsonNode account, String outcome, String summary) {
        String username = user.substring(0, Math.min(user.length(), 128));
        String employee = account.path("identity").asText();
        String source = client(request);
        var occurredAt = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        try {
            auditWriter.execute(() -> {
                try {
                    loginAudit.update("""
                            INSERT INTO personnel_audit.login_log (occurred_at,account,employee_no,source_ip,outcome,summary)
                            VALUES (?,?,?,?,?,?)
                            """, occurredAt, username, employee, source, outcome, summary);
                } catch (DataAccessException failure) {
                    LOG.warn("人员登录日志写入失败");
                }
            });
        } catch (RejectedExecutionException rejected) {
            LOG.warn("人员登录日志队列无法接收记录");
        }
    }

    @PreDestroy
    void stopAuditWriter() {
        auditWriter.shutdown();
        try {
            if (auditWriter.awaitTermination(2, TimeUnit.SECONDS)) {
                return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        int discarded = auditWriter.shutdownNow().size();
        LOG.warn("人员登录日志未及时写完，队列中剩余 {} 条", discarded);
    }

    private String group(JsonNode config, String user) {
        return config.path("bindings").path(user).asText(BUILTIN.containsKey(user) ? user : "");
    }

    private boolean active(JsonNode config, String group) {
        return config.path("groups").path(group).path("active").asBoolean(BUILTIN.containsKey(group));
    }

    String label(JsonNode config, String group) {
        return config.path("groups").path(group).path("label").asText(BUILTIN.getOrDefault(group, group));
    }

    private JsonNode policy(JsonNode config, String group) {
        var result = json.createObjectNode();
        var saved = config.path("content").path(group);
        if (saved.isMissingNode() && group.equals("superuser")) {
            catalog.path("nodes").forEach(key -> result.putArray(key.asText()).add("read").add("write"));
            result.putArray("scheduled-tasks::backup").add("read").add("write");
        } else if (saved.isObject()) {
            var keys = new java.util.HashSet<String>();
            catalog.path("keys").forEach(key -> keys.add(key.asText()));
            saved.fields().forEachRemaining(field -> {
                if (keys.contains(field.getKey())) {
                    result.set(field.getKey(), field.getValue());
                }
            });
        }
        return result;
    }

    private JsonNode restrict(JsonNode policy, JsonNode ceiling) {
        var result = json.createObjectNode();
        var keys = new java.util.HashSet<String>();
        policy.fieldNames().forEachRemaining(keys::add);
        ceiling.fieldNames().forEachRemaining(keys::add);
        keys.forEach(key -> {
            boolean defaultGrant = key.contains("::") && !key.equals("scheduled-tasks::backup");
            var grants = result.putArray(key);
            for (String grant : List.of("read", "write")) {
                if ((policy.has(key) ? has(policy.path(key), grant) : defaultGrant)
                        && (ceiling.has(key) ? has(ceiling.path(key), grant) : defaultGrant)) {
                    grants.add(grant);
                }
            }
        });
        return result;
    }


    static final Map<String, String> WORKBENCH = Map.of(
            "versions", "业务数据维护汇总", "overview", "业务总览", "basic_data", "基础数据汇总",
            "technical", "技术待办", "process_network", "待办 · 仓储网络", "process_forecast", "待办 · 需求预测",
            "process_replenishment", "待办 · 补库", "process_pr", "待办 · PR 审批",
            "process_segments", "待办 · 分组与目标", "process_ecn", "待办 · ECN");

    synchronized Object roleConfig(Access actor, JsonNode input) throws IOException {
        var config = (ObjectNode) config();
        if (input != null) {
            updateRoleConfig(actor, config, input);
            save(config);
        }
        var groups = groups(config);
        var contents = json.createObjectNode();
        groups.keySet().forEach(group -> contents.set(group, policy(config, group)));
        return Map.of("groups", groups, "system", List.of("admin", "superuser"),
                "builtIn", BUILTIN.keySet().stream().sorted().toList(), "workbenchOptions", WORKBENCH,
                "canEditAdminWorkbench", actor.admin(), "workbenchModules", config.path("workbench_modules").isObject()
                        ? config.path("workbench_modules") : json.createObjectNode(),
                "catalog", catalog.path("catalog"), "actions", catalog.path("actions"), "content", contents);
    }

    private void updateRoleConfig(Access actor, ObjectNode config, JsonNode input) {
        String action = input.path("action").asText("policy");
        String group = input.path("role").asText();
        var groups = groups(config);
        var content = config.withObjectProperty("content");
        if (!actor.admin() && (group.equals("superuser") || group.equals("admin"))) {
            throw new ResponseStatusException(FORBIDDEN, "仅系统管理员可修改系统权限组");
        }
        if (action.equals("workbench-modules")) {
            if (!groups.containsKey(group) || !input.path("modules").isArray()) {
                throw new IllegalArgumentException("工作台模块无效");
            }
            var selected = json.createArrayNode();
            for (var item : input.path("modules")) {
                if (!item.isTextual() || !WORKBENCH.containsKey(item.asText())) {
                    throw new IllegalArgumentException("工作台模块无效");
                }
                if (!has(selected, item.asText())) {
                    selected.add(item.asText());
                }
            }
            config.withObjectProperty("workbench_modules").set(group, selected);
            return;
        }
        String label = input.path("label").asText().strip();
        if ((action.equals("create") || action.equals("rename")) && (label.isEmpty() || label.length() > 60
                || groups.entrySet().stream().anyMatch(row -> !row.getKey().equals(group)
                        && row.getValue().get("label").equals(label)))) {
            throw new IllegalArgumentException("请输入未使用的组名，最多 60 个字符");
        }
        var custom = config.withObjectProperty("groups");
        if (action.equals("create")) {
            if (groups.containsKey(group) || !group.matches("[a-zA-Z][a-zA-Z0-9_-]{0,39}")) {
                throw new IllegalArgumentException("组标识须以英文字母开头，且唯一");
            }
            String source = input.path("source").asText("");
            if (!source.isEmpty() && (!groups.containsKey(source) || source.equals("admin") || source.equals("superuser"))) {
                throw new IllegalArgumentException("只能复制业务组");
            }
            custom.putObject(group).put("label", label).put("active", true);
            content.set(group, policy(config, source));
        } else if (group.equals("admin") || !groups.containsKey(group)) {
            throw new IllegalArgumentException("系统权限组受保护或权限组不存在");
        } else if (action.equals("policy")) {
            var policy = input.path("policy");
            if (!policy.isObject()) {
                throw new IllegalArgumentException("内容权限无效");
            }
            policy.fields().forEachRemaining(field -> {
                var grants = field.getValue();
                if (!has(catalog.path("keys"), field.getKey()) || !grants.isArray() || grants.size() > 2
                        || grants.size() > 0 && !grants.get(0).asText().equals("read")
                        || grants.size() == 2 && !grants.get(1).asText().equals("write")) {
                    throw new IllegalArgumentException("内容权限无效");
                }
            });
            content.set(group, policy);
        } else if (action.equals("rename") && !BUILTIN.containsKey(group)) {
            ((ObjectNode) custom.get(group)).put("label", label);
        } else if (action.equals("active") && !BUILTIN.containsKey(group)) {
            boolean active = input.path("active").asBoolean(false);
            if (!active && names(config.path("users")).stream().anyMatch(name -> group(config, name).equals(group))) {
                throw new IllegalArgumentException("请先转移该组的账号");
            }
            ((ObjectNode) custom.get(group)).put("active", active);
        } else {
            throw new IllegalArgumentException("权限组操作无效");
        }
        config.put("version", 2);
    }

    private void applyNetwork(JsonNode input) throws IOException {
        String user = input.path("username").asText("").strip();
        String identity = input.path("identity").asText("").strip();
        if (!input.path("username").isTextual() || !user.matches("[\\p{L}\\p{N}_.-]{2,40}")) {
            throw new IllegalArgumentException("用户名须为 2–40 个字，可用文字、数字、下划线、点和连字符");
        }
        if (!input.path("identity").isTextual() || identity.isEmpty() || identity.length() > 80) {
            throw new IllegalArgumentException("请输入申请原因，最多 80 个字符");
        }
        var config = (ObjectNode) config();
        var applications = config.withObjectProperty("applications");
        if (BUILTIN.keySet().stream().anyMatch(user::equalsIgnoreCase)
                || names(config.path("users")).stream().anyMatch(user::equalsIgnoreCase)) {
            throw new IllegalArgumentException("该用户名已被使用，请换一个");
        }
        for (String previous : names(applications)) {
            if (previous.equalsIgnoreCase(user)) {
                if (!applications.path(previous).path("status").asText().equals("rejected")) {
                    throw new IllegalArgumentException("该用户名已有申请，请等待管理员处理");
                }
                applications.remove(previous);
            }
        }
        var account = applications.putObject(user).put("identity", identity).put("id", Http.token()).put("status", "pending");
        setPassword(account, input.path("password"));
        save(config);
    }

    boolean rocky() {
        return NetworkDatabase.rocky(jdbc);
    }

    synchronized int apply(HttpServletRequest request, JsonNode input) throws IOException {
        if (!rocky()) {
            applyNetwork(input);
            return 0;
        }
        var username = input.path("username");
        String user = username.isTextual() ? username.asText() : "";
        String accountKey = "apply:user:" + user.substring(0, Math.min(128, user.length()));
        String sourceKey = "apply:ip:" + client(request);
        long now = clock.instant().getEpochSecond();
        int delay = (int) Math.max(0, Math.max(until(accountKey), until(sourceKey)) - now);
        if (delay > 0) {
            return delay;
        }

        var reason = input.path("identity");
        String identity = reason.asText("").strip();
        if (!user.matches("[1-9][0-9]{0,39}")) {
            throw new IllegalArgumentException("工号须为正整数");
        }
        if (!reason.isTextual() || identity.isEmpty() || identity.codePointCount(0, identity.length()) > 80) {
            throw new IllegalArgumentException("请输入申请原因，最多 80 个字符");
        }

        var config = (ObjectNode) config();
        var applications = config.withObjectProperty("applications");
        var application = json.createObjectNode().put("identity", identity)
                .put("id", Http.token()).put("status", "pending");
        setPassword(application, input.path("password"));

        var previous = applications.path(user);
        if (!config.path("users").has(user) && (previous.isMissingNode()
                || previous.path("status").asText().equals("rejected"))) {
            applications.set(user, application);
            save(config);
        }
        long completed = clock.instant().getEpochSecond();
        fail(accountKey, completed, 5);
        fail(sourceKey, completed, 30);
        return 0;
    }

    Object users() throws IOException {
        var config = config();
        var result = new ArrayList<Map<String, Object>>();
        var logins = new LinkedHashMap<String, Object>();
        jdbc.queryForList("""
                SELECT account,to_char(max(occurred_at) AT TIME ZONE 'Asia/Shanghai',
                  'YYYY-MM-DD HH24:MI:SS') AS timestamp
                FROM personnel_audit.login_log WHERE outcome='success' GROUP BY account
                """).forEach(row -> logins.put((String) row.get("account"), row.get("timestamp")));
        config.path("users").fields().forEachRemaining(field -> {
            String user = field.getKey();
            String group = group(config, user);
            var account = field.getValue();
            var item = new LinkedHashMap<String, Object>();
            item.put("username", user);
            item.put("identity", account.path("identity").asText(""));
            item.put("group", group.isEmpty() ? null : group);
            item.put("groupLabel", group.isEmpty() ? "未绑定" : label(config, group));
            item.put("protected", user.equals("admin"));
            item.put("locked", account.path("locked").asBoolean(false));
            item.put("passwordConfigured", passwordConfigured(account));
            item.put("lastLoginAt", logins.get(user));
            result.add(item);
        });
        var applications = new ArrayList<Map<String, String>>();
        config.path("applications").fields().forEachRemaining(field -> applications.add(Map.of(
                "username", field.getKey(), "id", field.getValue().path("id").asText(),
                "identity", field.getValue().path("identity").asText(), "status", field.getValue().path("status").asText())));
        var groups = new LinkedHashMap<String, String>();
        groups(config).forEach((key, value) -> {
            if (!key.equals("admin") && active(config, key)) {
                groups.put(key, label(config, key));
            }
        });
        return Map.of("accounts", result, "applications", applications, "groups", groups);
    }

    synchronized boolean adminPasswordConfigured() throws IOException {
        return passwordConfigured(config().path("users").path("admin"));
    }

    synchronized void establishAdminPassword(HttpServletRequest request, JsonNode input) throws IOException {
        verifyOrigin(request);
        if (!directLocal(request)) {
            throw new ResponseStatusException(FORBIDDEN, "请从本地地址操作");
        }
        var config = (ObjectNode) config();
        var account = config.path("users").path("admin");
        if (!account.isObject()) {
            throw new IllegalArgumentException("未配置管理员账号");
        }
        if (passwordConfigured(account)) {
            throw new ResponseStatusException(FORBIDDEN, "管理员密码已设置，请登录后修改");
        }
        setPassword((ObjectNode) account, input.path("password"));
        save(config);
    }

    synchronized void resetPassword(JsonNode input) throws IOException {
        var config = (ObjectNode) config();
        String user = input.path("account").asText();
        if (!config.path("users").path(user).isObject()) {
            throw new IllegalArgumentException("请选择可设置密码的账号");
        }
        setPassword((ObjectNode) config.path("users").path(user), input.path("password"));
        save(config);
        revoke(user);
    }

    synchronized void userAction(JsonNode input) throws IOException {
        String user = input.path("username").asText();
        String action = input.path("action").asText();
        if (user.isEmpty() || user.equals("admin")) {
            throw new IllegalArgumentException("请选择可管理的账号或申请");
        }
        var config = (ObjectNode) config();
        var users = config.withObjectProperty("users");
        var applications = config.withObjectProperty("applications");
        var bindings = config.withObjectProperty("bindings");
        String group = input.path("group").asText();
        if ((action.equals("match") || action.equals("bind")) && (group.equals("admin") || !active(config, group))) {
            throw new IllegalArgumentException("请选择可分配且已启用的角色组");
        }
        if (List.of("approve", "reject", "ignore", "match").contains(action)) {
            var record = applications.path(user);
            String status = record.path("status").asText();
            if (!record.isObject() || !record.path("id").asText().equals(input.path("id").asText())
                    || !(action.equals("match") ? status.equals("approved") : List.of("pending", "ignored").contains(status))) {
                throw new IllegalArgumentException("申请状态已变更，请刷新后重试");
            }
            if (action.equals("match")) {
                if (users.has(user)) {
                    throw new IllegalArgumentException("该账号已存在，请刷新后重试");
                }
                var account = users.putObject(user);
                for (String field : List.of("identity", "salt", "hash")) {
                    account.set(field, record.get(field));
                }
                bindings.put(user, group);
                applications.remove(user);
            } else {
                var application = (ObjectNode) record;
                application.put("status", Map.of("approve", "approved", "reject", "rejected", "ignore", "ignored").get(action));
                if (action.equals("reject")) {
                    application.remove(List.of("salt", "hash"));
                }
            }
        } else {
            if (!users.path(user).isObject()) {
                throw new IllegalArgumentException("账号不存在，请刷新后重试");
            }
            switch (action) {
                case "bind" -> bindings.put(user, group);
                case "lock", "unlock" -> ((ObjectNode) users.path(user)).put("locked", action.equals("lock"));
                case "delete" -> {
                    users.remove(user);
                    bindings.remove(user);
                }
                default -> throw new IllegalArgumentException("用户管理操作无效");
            }
        }
        save(config);
        if (List.of("bind", "lock", "delete").contains(action)) {
            revoke(user);
        }
    }

    private static void setPassword(ObjectNode account, JsonNode password) {
        String value = password.asText();
        int count = value.codePointCount(0, value.length());
        if (!password.isTextual() || count < 12 || count > 128) {
            throw new IllegalArgumentException("请输入 12–128 字符的专用密码");
        }
        String salt = Http.hex(Http.bytes(16));
        account.put("salt", salt).put("hash", passwordHash(value, salt));
    }

    private void revoke(String user) {
        sessions.values().removeIf(session -> session.username().equals(user));
    }

    private Map<String, Map<String, Object>> groups(JsonNode config) {
        var groups = new java.util.TreeMap<String, Map<String, Object>>();
        BUILTIN.keySet().forEach(key -> groups.put(key, Map.of("label", label(config, key), "active", active(config, key))));
        config.path("groups").fieldNames().forEachRemaining(
                key -> groups.put(key, Map.of("label", label(config, key), "active", active(config, key))));
        return groups;
    }

    private static List<String> names(JsonNode object) {
        List<String> names = new ArrayList<>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private void save(ObjectNode config) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        var store = Files.getFileStore(parent);
        Path temporary = store.supportsFileAttributeView("posix")
                ? Files.createTempFile(parent, ".role-access-", ".tmp",
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")))
                : Files.createTempFile(parent, ".role-access-", ".tmp");
        try {
            json.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), config);
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    JsonNode catalog() {
        return catalog;
    }

    List<String> hidden(Access access) {
        List<String> selectors = new ArrayList<>();
        if (!access.admin()) {
            catalog.path("catalog").forEach(section -> section.path("pages").forEach(page -> {
                String key = page.path("key").asText();
                if (!has(access.policy().path(key), "read")) {
                    selectors.add("#nav-" + key);
                    selectors.add("#" + key + "-page");
                }
            }));
        }
        return selectors;
    }

    static boolean has(JsonNode list, String value) {
        for (JsonNode item : list) {
            if (item.isTextual() && item.asText().equals(value)) {
                return true;
            }
        }
        return false;
    }
}
