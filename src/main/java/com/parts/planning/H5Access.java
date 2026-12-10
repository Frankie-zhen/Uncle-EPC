package com.parts.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
@Profile("h5 | h5-owner")
class H5Access {
    static final String COOKIE = "standard_epc_h5_access";
    private static final String SCHEMA = "standard_epc_h5_access.";
    private final JdbcTemplate jdbc;
    private final EpcCatalog catalog;
    private final EpcProjection projection;
    private final ObjectMapper json;
    private final String url;

    H5Access(JdbcTemplate jdbc, EpcCatalog catalog, EpcProjection projection, ObjectMapper json,
            @Value("${PLANNING_JAVA_H5_PORT:8125}") int port) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.projection = projection;
        this.json = json;
        this.url = "http://127.0.0.1:" + port;
    }

    record Access(String id, String employee, String ip, Set<String> products) {}
    record Session(String token, Access access, long age) {}
    private record Invite(String id, double expires, Set<String> products, int maxIps) {}

    @Transactional
    public Session authenticate(JsonNode input, String ip) {
        String employee = input.path("employee").asText("").strip();
        if (!input.path("employee").isTextual() || !employee.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,31}")) {
            throw new IllegalArgumentException("请填写工号（1–32 位字母、数字、短横线或下划线）");
        }
        String code = input.path("code").asText("").replaceAll("(?U)[-\\s]", "").toUpperCase(Locale.ROOT);
        if (!code.matches("[A-F0-9]{24}")) {
            throw denied("邀请码无效，请检查后重试");
        }
        checkEnabled();
        double now = now();
        var invites = jdbc.query("SELECT id,expires,products,max_ips FROM " + SCHEMA
                + "invitation_codes WHERE digest=? AND revoked=0 AND expires>? FOR UPDATE",
                (row, n) -> new Invite(row.getString(1), row.getDouble(2), products(row.getString(3)), row.getInt(4)),
                Http.digest(code), now);
        if (invites.isEmpty()) {
            throw denied("邀请码无效、已撤销或已到期");
        }
        var invite = invites.getFirst();
        if (invite.products().isEmpty()) {
            throw denied("此邀请码尚未开放可访问机型，请联系提供方");
        }
        boolean bound = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM " + SCHEMA
                + "invitation_ips WHERE invite_id=? AND ip=?)", Boolean.class, invite.id(), ip));
        if (!bound) {
            if (boundIps(invite.id()) >= invite.maxIps()) {
                throw denied("此邀请码的 " + invite.maxIps() + " 个 IP 名额已用完，当前 IP 无法使用，请联系提供方");
            }
            jdbc.update("INSERT INTO " + SCHEMA + "invitation_ips VALUES (?,?,?,?)", invite.id(), ip, now, now);
        }
        double expires = Math.min(invite.expires(), now + 7 * 86_400);
        String session = Http.token();
        jdbc.update("INSERT INTO " + SCHEMA + "access_sessions VALUES (?,?,?,?,?)",
                Http.digest(session), invite.id(), ip, employee, expires);
        return new Session(session, new Access(invite.id(), employee, ip, invite.products()), (long) (expires - now));
    }

    @Transactional(readOnly = true)
    public Access authorize(String token, String ip) {
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            throw denied("请填写邀请码和工号后进入图册");
        }
        checkEnabled();
        double now = now();
        var rows = jdbc.query("""
                SELECT s.invite_id,s.employee,s.ip,i.products FROM standard_epc_h5_access.access_sessions s
                JOIN standard_epc_h5_access.invitation_codes i ON i.id=s.invite_id
                JOIN standard_epc_h5_access.invitation_ips b ON b.invite_id=s.invite_id AND b.ip=s.ip
                WHERE s.digest=? AND s.ip=? AND s.expires>? AND i.revoked=0 AND i.expires>?
                """, (row, n) -> new Access(row.getString(1), row.getString(2), row.getString(3),
                products(row.getString(4))), Http.digest(token), ip, now, now);
        if (rows.isEmpty()) {
            throw denied("会话已失效或 IP 已变化，请重新填写邀请码和工号");
        }
        Access access = rows.getFirst();
        if (access.products().isEmpty()) {
            throw denied("此邀请码当前没有可访问机型，请联系提供方");
        }
        return access;
    }

    @Transactional
    public void observe(Access access, String client, boolean page, String product) {
        double now = now();
        jdbc.update("""
                INSERT INTO standard_epc_h5_access.access_visits AS visits VALUES (?,?,?,?,?,1,?,?)
                ON CONFLICT (invite_id,employee,ip) DO UPDATE SET last_seen=excluded.last_seen,
                  visits=visits.visits+?,client=excluded.client,
                  last_product=CASE WHEN excluded.last_product<>'' THEN excluded.last_product ELSE visits.last_product END
                """, access.id(), access.employee(), access.ip(), now, now, client, product, page ? 1 : 0);
        jdbc.update("UPDATE " + SCHEMA + "invitation_ips SET last_seen=? WHERE invite_id=? AND ip=?",
                now, access.id(), access.ip());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> ownerState() {
        var invites = jdbc.queryForList("SELECT id,label,expires,revoked,created,max_ips,products FROM "
                + SCHEMA + "invitation_codes ORDER BY created DESC");
        for (var invite : invites) {
            invite.put("products", products((String) invite.get("products")));
            invite.put("ips", jdbc.queryForList("SELECT ip,first_seen,last_seen FROM " + SCHEMA
                    + "invitation_ips WHERE invite_id=? ORDER BY first_seen", invite.get("id")));
        }
        var visitors = jdbc.queryForList("""
                SELECT v.*,i.label AS invite_label FROM standard_epc_h5_access.access_visits v
                JOIN standard_epc_h5_access.invitation_codes i ON i.id=v.invite_id
                ORDER BY last_seen DESC LIMIT 200
                """);
        var counts = jdbc.queryForMap("SELECT count(*) AS visitor_count,coalesce(sum(visits),0) AS visits FROM "
                + SCHEMA + "access_visits");
        var result = new LinkedHashMap<String, Object>(counts);
        result.put("enabled", "1".equals(setting("enabled")));
        result.put("url", url);
        result.put("invites", invites);
        result.put("visitors", visitors);
        result.put("legacy_visitor_count", jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + "visitors", Long.class));
        result.put("access", "invitation-employee-iplimit-models");
        result.put("updated", catalog.updated());
        result.put("models", catalog.models(null));
        return result;
    }

    @Transactional
    public Map<String, Object> action(JsonNode input) {
        String action = input.path("action").asText();
        String id = input.path("id").asText();
        switch (action) {
            case "create":
                return create(input);
            case "limit":
                changeLimit(input, id);
                break;
            case "scope":
                if (jdbc.update("UPDATE " + SCHEMA + "invitation_codes SET products=? WHERE id=?",
                        encode(scope(input, false)), id) == 0) {
                    throw new IllegalArgumentException("邀请码不存在");
                }
                break;
            case "revoke":
                jdbc.update("UPDATE " + SCHEMA + "invitation_codes SET revoked=1 WHERE id=?", id);
                break;
            case "toggle":
                if (!input.path("enabled").isBoolean()) {
                    throw new IllegalArgumentException("开关值无效");
                }
                set("enabled", input.path("enabled").asBoolean() ? "1" : "0");
                break;
            case "url":
                if (!url.equals(input.path("url").asText().replaceFirst("/+$", ""))) {
                    throw new IllegalArgumentException("访问地址使用当前标准版 H5 本机地址");
                }
                set("url", url);
                break;
            case "refresh":
                return refresh();
            default:
                throw new IllegalArgumentException("操作无效");
        }
        return ownerState();
    }

    private Map<String, Object> refresh() {
        boolean sourceChanged = projection.sync();
        String signature = jdbc.queryForObject("""
                SELECT md5(jsonb_build_object(
                  'catalog', (SELECT jsonb_agg(to_jsonb(c) ORDER BY product) FROM epc.epc_product_catalog c),
                  'directories', (SELECT jsonb_agg(to_jsonb(d) ORDER BY product) FROM epc.epc_directories d),
                  'photos', (SELECT jsonb_agg(to_jsonb(p)-'content' || jsonb_build_object('length',octet_length(content))
                      ORDER BY kind,photo_key) FROM epc.epc_photos p),
                  'faults', (SELECT jsonb_agg(to_jsonb(f) ORDER BY id) FROM epc.epc_faults f),
                  'mappings', (SELECT jsonb_agg(to_jsonb(m) ORDER BY product) FROM epc.epc_module_mappings m)
                )::text)
                """, String.class);
        boolean changed = !signature.equals(setting("content_signature"));
        set("content_signature", signature);
        set("data_revision", java.util.UUID.randomUUID().toString());
        var result = ownerState();
        result.put("refresh", Map.of("changed", changed || sourceChanged, "source_changed", sourceChanged,
                "content_changed", changed, "checked_at", now()));
        return result;
    }

    String revision() {
        return setting("data_revision");
    }

    private Map<String, Object> create(JsonNode input) {
        var products = scope(input, true);
        int max = maxIps(input.path("max_ips"), 5);
        String label = input.path("label").asText("").strip();
        label = label.substring(0, Math.min(100, label.length()));
        int days = input.path("days").isMissingNode() ? 7 : input.path("days").asInt(0);
        if (label.isEmpty() || days < 1 || days > 365) {
            throw new IllegalArgumentException("请填写邀请备注，期限为 1–365 天");
        }
        String raw = Http.hex(Http.bytes(12)).toUpperCase(Locale.ROOT);
        String code = raw.replaceAll("(.{4})(?=.)", "$1-");
        double now = now();
        jdbc.update("INSERT INTO " + SCHEMA + "invitation_codes (id,label,digest,expires,created,max_ips,products)"
                + " VALUES (?,?,?,?,?,?,?)", Http.hex(Http.bytes(8)), label, Http.digest(raw), now + days * 86_400,
                now, max, encode(products));
        return Map.of("code", code, "link", url + "/#invite=" + code, "max_ips", max);
    }

    private void changeLimit(JsonNode input, String id) {
        int max = maxIps(input.path("max_ips"), 0);
        if (jdbc.queryForList("SELECT id FROM " + SCHEMA + "invitation_codes WHERE id=? FOR UPDATE", String.class, id).isEmpty()) {
            throw new IllegalArgumentException("邀请码不存在");
        }
        long count = boundIps(id);
        if (max < count) {
            throw new IllegalArgumentException("已绑定 " + count + " 个 IP，上限不能低于已绑定数量；如需全部停用，请撤销邀请");
        }
        jdbc.update("UPDATE " + SCHEMA + "invitation_codes SET max_ips=? WHERE id=?", max, id);
    }

    private Set<String> scope(JsonNode input, boolean required) {
        var entries = input.path("products");
        var known = catalog.models(null).stream().map(row -> (String) row.get("product")).collect(Collectors.toSet());
        if (!entries.isArray()) {
            throw new IllegalArgumentException("请从现有 EPC 机型中选择可访问机型");
        }
        Set<String> result = new TreeSet<>();
        for (var entry : entries) {
            if (!entry.isTextual() || !known.contains(entry.asText())) {
                throw new IllegalArgumentException("请从现有 EPC 机型中选择可访问机型");
            }
            result.add(entry.asText());
        }
        if (result.isEmpty() && required) {
            throw new IllegalArgumentException("请至少选择一个可访问机型");
        }
        return result;
    }

    private static int maxIps(JsonNode input, int fallback) {
        if (input.isMissingNode() && fallback != 0) {
            return fallback;
        }
        if (!input.isIntegralNumber() || !input.canConvertToInt() || input.intValue() < 1) {
            throw new IllegalArgumentException("IP 数量上限须为 1–2147483647 的整数");
        }
        return input.intValue();
    }

    private long boundIps(String id) {
        return jdbc.queryForObject("SELECT count(*) FROM " + SCHEMA + "invitation_ips WHERE invite_id=?", Long.class, id);
    }

    private void checkEnabled() {
        if (!"1".equals(setting("enabled"))) {
            throw denied("EPC 访问已暂停，请稍后再试");
        }
    }

    private String setting(String key) {
        var rows = jdbc.queryForList("SELECT value FROM " + SCHEMA + "settings WHERE key=?", String.class, key);
        return rows.isEmpty() ? "" : rows.getFirst();
    }

    private void set(String key, String value) {
        jdbc.update("INSERT INTO " + SCHEMA + "settings VALUES (?,?) ON CONFLICT (key) DO UPDATE SET value=excluded.value",
                key, value);
    }

    private Set<String> products(String value) {
        try {
            return Collections.unmodifiableSet(new TreeSet<>(json.readValue(value, new TypeReference<java.util.List<String>>() {})));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("邀请码的机型数据无效", failure);
        }
    }

    private String encode(Set<String> values) {
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static ResponseStatusException denied(String reason) {
        return new ResponseStatusException(FORBIDDEN, reason);
    }

    private static double now() {
        Instant now = Instant.now();
        return now.getEpochSecond() + now.getNano() / 1_000_000_000.0;
    }
}
