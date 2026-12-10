package com.parts.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("!h5 & !h5-owner")
class MainController {
    private final RoleSessions roles;
    private final EpcCatalog epc;
    private final RockyNotices rockyNotices;
    private final PersonnelAudit audit;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    MainController(RoleSessions roles, EpcCatalog epc, RockyNotices rockyNotices,
            PersonnelAudit audit, JdbcTemplate jdbc, ObjectMapper json) {
        this.roles = roles;
        this.epc = epc;
        this.rockyNotices = rockyNotices;
        this.audit = audit;
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping("/api/health")
    ResponseEntity<?> health(HttpServletRequest request) {
        roles.origin(request);
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return ResponseEntity.ok(Map.of("service", "planning-tool", "status", "ok"));
        } catch (DataAccessException failure) {
            return ResponseEntity.status(SERVICE_UNAVAILABLE)
                    .body(Map.of("service", "planning-tool", "status", "unavailable"));
        }
    }

    @GetMapping("/")
    ResponseEntity<?> home(HttpServletRequest request) throws IOException {
        roles.origin(request);
        if (!roles.configured()) {
            return loginPage(request);
        }
        var user = roles.access(request);
        if (user == null) {
            return loginPage(request);
        }
        var config = roles.config();
        var owners = roles.catalog().path("owners");
        var tabs = new LinkedHashMap<String, Boolean>();
        if (!user.admin()) {
            owners.fields().forEachRemaining(field -> tabs.put(field.getKey(),
                    user.allows(field.getValue().asText(), field.getKey(), "read")));
        }
        boolean workbench = config.path("workbench_modules").has(user.group())
                ? !config.path("workbench_modules").path(user.group()).isEmpty() : user.admin();
        var hidden = roles.hidden(user);
        if (!workbench) {
            hidden.add("#nav-workbench");
            hidden.add("#workbench-page");
        }
        String selectors = String.join(",", hidden);
        String rules = selectors.isEmpty() ? "" : selectors + "{display:none!important}";
        rules += "[data-role-hidden]{display:none!important}";
        rules += "#app-navigation details:not(:has(.subnav .nav:not([data-role-hidden]))){display:none!important}";
        rules += "#app-navigation > div:not(:has(.nav:not([data-role-hidden]))){display:none!important}";
        var payload = json.createObjectNode();
        payload.put("hidden", selectors).put("full", user.admin()).put("workbenchAdmin", user.admin())
                .put("workbenchEnabled", workbench).put("group", user.group()).put("label", user.label())
                .put("username", user.username()).put("lifecycleSync", false);
        payload.set("owners", owners);
        payload.set("tabs", json.valueToTree(tabs));
        payload.set("policy", user.policy());
        String controls = "<div class=\"role-account-controls\" aria-label=\"账号操作\">"
                + HtmlUtils.htmlEscape(user.label())
                + (permits(user, "epc-manual", "read") ? " <a href=\"/epc-h5/\">EPC H5</a>" : "")
                + (canConfigure(user) ? " <a href=\"/roles\">权限配置</a>" : "")
                + (user.manager() ? " <a href=\"/roles/login-log\">登录日志</a>"
                        + " <a href=\"/roles/operation-log\">操作日志</a>" : "")
                + (user.admin() ? " <a href=\"/roles/users\">用户管理</a>" : "")
                + (user.preview() ? " <button type=\"button\" id=\"end-role-preview\">结束预览</button>" : "")
                + " <button type=\"button\" id=\"role-sign-out\">退出登录</button></div>";
        String script = """
                <script src="/role-content.js"></script><script>
                function bindAccountAction(id, url, next) {
                    document.getElementById(id)?.addEventListener('click', async () => {
                        const response = await fetch(url, {method:'POST', headers:{'Content-Type':'application/json'}, body:'{}'});
                        if (response.ok) location.replace(next);
                        else alert('操作失败，请重试');
                    });
                }
                bindAccountAction('role-sign-out', '/roles/logout', '/roles/sign-in');
                bindAccountAction('end-role-preview', '/roles/end-preview', '/roles');
                </script>
                """;
        String page = Http.html("main", "index.html").replace("__TOKEN__", user.token())
                .replace("</head>", "<style>" + rules + "</style></head>")
                .replaceFirst("<main\\b", java.util.regex.Matcher.quoteReplacement(controls + "<main"))
                .replace("</body>", "<script>window.roleContent=" + scriptJson(payload) + ";</script>" + script + "</body>");
        var output = ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, "text/html; charset=utf-8");
        if (!user.newCookie().isEmpty()) {
            output.header(HttpHeaders.SET_COOKIE, roleCookie(request, user.newCookie(), RoleSessions.SESSION_SECONDS));
        }
        return output.body(page.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/{file:[A-Za-z0-9-]+\\.(?:js|css)}")
    ResponseEntity<?> asset(HttpServletRequest request, @PathVariable String file) throws IOException {
        roles.origin(request);
        return Http.asset("main", file);
    }

    @GetMapping("/roles/sign-in")
    ResponseEntity<?> loginPage(HttpServletRequest request) throws IOException {
        roles.origin(request);
        return Http.asset("main", roles.rocky() ? "role-login-rocky.html" : "role-login.html");
    }

    @GetMapping("/roles/admin-password")
    Object adminPassword(HttpServletRequest request) throws IOException {
        localOperator(request);
        return Map.of("configured", roles.adminPasswordConfigured());
    }

    @PostMapping("/roles/admin-password")
    ResponseEntity<?> establishAdminPassword(HttpServletRequest request) throws IOException {
        roles.establishAdminPassword(request, roleBody(request));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/roles/local-admin")
    ResponseEntity<?> localAdminPage(HttpServletRequest request) {
        localOperator(request);
        return Http.binary("text/html; charset=utf-8", """
                <!doctype html><meta charset="utf-8"><title>主机管理员</title>
                <form method="post"><button>确认以主机管理员进入</button></form>
                """.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/roles/local-admin")
    ResponseEntity<?> localAdminLogin(HttpServletRequest request) throws IOException {
        String token = roles.issueLocalAdmin(request);
        return ResponseEntity.status(SEE_OTHER)
                .header(HttpHeaders.SET_COOKIE, roleCookie(request, token, RoleSessions.SESSION_SECONDS))
                .header(HttpHeaders.LOCATION, "/")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .build();
    }

    @PostMapping("/roles/login")
    ResponseEntity<?> login(HttpServletRequest request) throws IOException {
        return sessionResponse(request, roles.login(request, roleBody(request)));
    }

    @PostMapping("/roles/apply")
    ResponseEntity<?> apply(HttpServletRequest request) throws IOException {
        int delay = roles.apply(request, roleBody(request));
        if (delay > 0) {
            return ResponseEntity.status(TOO_MANY_REQUESTS)
                    .body(Map.of("error", "申请尝试过多，请稍后重试", "retry_after", delay));
        }
        return ResponseEntity.status(CREATED).body(Map.of("ok", true));
    }

    @PostMapping("/roles/logout")
    ResponseEntity<?> logout(HttpServletRequest request) throws IOException {
        roleBody(request);
        roles.logout(request);
        return sessionResponse(request, "signed-out");
    }

    @GetMapping("/roles/me")
    Object identity(HttpServletRequest request) throws IOException {
        var access = signedIn(request);
        return Map.of("username", access.username(), "group", access.group(), "role", access.label(),
                "manage", access.manager(), "manageConfig", canConfigure(access), "preview", access.preview(), "manageUsers", access.admin(),
                "viewPersonnelLogs", access.manager(), "policy", access.policy());
    }

    @GetMapping("/roles")
    ResponseEntity<?> rolesPage(HttpServletRequest request) throws IOException {
        if (roles.access(request) == null) {
            return loginPage(request);
        }
        requireConfigManager(request);
        return Http.asset("main", "role-access.html");
    }

    @GetMapping("/roles/config")
    Object readConfig(HttpServletRequest request) throws IOException {
        return roles.roleConfig(requireConfigManager(request), null);
    }

    @PostMapping("/roles/config")
    Object writeConfig(HttpServletRequest request) throws IOException {
        var actor = requireConfigManager(request);
        var next = roles.roleConfig(actor, roleBody(request));
        audit.operation(actor, request, "权限配置", "修改权限配置");
        return next;
    }

    @GetMapping("/roles/users")
    ResponseEntity<?> users(HttpServletRequest request) throws IOException {
        requireAdmin(request);
        String page = Http.html("main", "role-users.html").replace("__USER_ACCOUNTS__", scriptJson(roles.users()));
        return Http.binary("text/html; charset=utf-8", page.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/roles/users/action")
    Object userAction(HttpServletRequest request) throws IOException {
        var actor = requireAdmin(request);
        roles.userAction(roleBody(request));
        audit.operation(actor, request, "用户管理", "修改用户");
        return Map.of("ok", true);
    }

    @PostMapping("/roles/account-password")
    Object accountPassword(HttpServletRequest request) throws IOException {
        var actor = requireAdmin(request);
        roles.resetPassword(roleBody(request));
        audit.operation(actor, request, "用户管理", "重置账号密码");
        return Map.of("ok", true);
    }

    @PostMapping("/roles/preview")
    ResponseEntity<?> preview(HttpServletRequest request) throws IOException {
        var actor = requireConfigManager(request);
        return sessionResponse(request, roles.preview(request, actor, roleBody(request).path("role").asText()));
    }

    @PostMapping("/roles/end-preview")
    ResponseEntity<?> endPreview(HttpServletRequest request) throws IOException {
        roleBody(request);
        return sessionResponse(request, roles.endPreview(request, signedIn(request)));
    }

    @GetMapping({"/roles/login-log", "/roles/operation-log"})
    ResponseEntity<?> auditPage(HttpServletRequest request) throws IOException {
        manager(request);
        return Http.asset("main", request.getRequestURI().endsWith("login-log")
                ? "personnel-login-log.html" : "personnel-operation-log.html");
    }

    @GetMapping({"/api/personnel-audit/logins", "/api/personnel-audit/operations"})
    Object auditRows(HttpServletRequest request, @RequestParam Map<String, String> params) throws IOException {
        manager(request);
        return audit.query(request.getRequestURI().endsWith("logins"), params);
    }

    @GetMapping("/epc-h5/")
    ResponseEntity<?> pcViewer(HttpServletRequest request) throws IOException {
        if (roles.access(request) == null) {
            return ResponseEntity.status(SEE_OTHER).header(HttpHeaders.LOCATION, "/roles/sign-in?next=epc-h5").build();
        }
        require(request, "epc-manual", "read");
        String page = Http.html("h5", "index.html").replace("<head>", "<head><meta name=\"epc-pc-role\">");
        for (String asset : java.util.List.of("style.css", "app.js", "epc-cart.js", "epc-cart.css")) {
            page = page.replace("/" + asset, "/epc-h5/" + asset);
        }
        return Http.binary("text/html; charset=utf-8", page.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping({"/epc-h5/app.js", "/epc-h5/style.css", "/epc-h5/epc-cart.js", "/epc-h5/epc-cart.css"})
    ResponseEntity<?> pcViewerAsset(HttpServletRequest request) throws IOException {
        require(request, "epc-manual", "read");
        String file = request.getRequestURI().substring("/epc-h5/".length());
        return Http.asset(file.startsWith("epc-cart.") ? "main" : "h5", file);
    }

    @GetMapping("/epc-h5/api/status")
    Object pcStatus(HttpServletRequest request) throws IOException {
        require(request, "epc-manual", "read");
        return Map.of("active", true, "products", epc.models(null).stream().map(row -> row.get("product")).toList(),
                "revision", epc.updated());
    }

    @GetMapping("/epc-h5/api/models")
    Object pcModels(HttpServletRequest request) throws IOException {
        require(request, "epc-manual", "read");
        return epc.models(null);
    }

    @GetMapping("/epc-h5/api/product")
    Object pcProduct(HttpServletRequest request, @RequestParam(defaultValue = "") String product) throws IOException {
        require(request, "epc-manual", "read");
        if (epc.models(null).stream().noneMatch(row -> row.get("product").equals(product))) {
            throw new ResponseStatusException(FORBIDDEN, "无权访问该机型");
        }
        return epc.product(product, true);
    }

    @GetMapping("/epc-h5/api/photo")
    ResponseEntity<?> pcPhoto(HttpServletRequest request, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String key) throws IOException {
        require(request, "epc-manual", "read");
        var photo = epc.photo(kind, key, null);
        return Http.binary(photo.mime(), photo.content());
    }

    @GetMapping({"/epc-h5/api/tn", "/api/epc/tn/manual", "/api/epc/tn/manage"})
    Object notices(HttpServletRequest request, @RequestParam(defaultValue = "") String product,
            @RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String id,
            @RequestParam(defaultValue = "") String sku) throws IOException {
        require(request, request.getRequestURI().endsWith("/manage") ? "epc-tn" : "epc-manual", "read");
        if (rockyNotices.active()) {
            return rockyNotices.notices(kind.strip(), id.strip(), product.strip(), sku.strip(),
                    request.getRequestURI().endsWith("/manual"));
        }
        return epc.notices(product.strip());
    }

    @GetMapping({"/epc-h5/api/tn-pdf", "/api/epc/tn/pdf", "/api/epc/tn/manage-pdf"})
    ResponseEntity<?> noticePdf(HttpServletRequest request, @RequestParam(defaultValue = "") String product,
            @RequestParam(defaultValue = "") String code) throws IOException {
        require(request, request.getRequestURI().endsWith("/manage-pdf") ? "epc-tn" : "epc-manual", "read");
        byte[] content;
        if (rockyNotices.active()) {
            try {
                content = rockyNotices.pdf(code.strip());
            } catch (ResponseStatusException missing) {
                if (request.getRequestURI().startsWith("/epc-h5/") && missing.getStatusCode().equals(NOT_FOUND)) {
                    throw new ResponseStatusException(BAD_REQUEST, missing.getReason());
                }
                throw missing;
            }
        } else {
            content = epc.noticePdf(product.strip(), code.strip());
        }
        return Http.binary("application/pdf", content);
    }

    @PostMapping({"/api/epc/tn/create", "/api/epc/tn/replace", "/api/epc/tn/delete"})
    Object maintain(HttpServletRequest request) throws IOException {
        String action = request.getRequestURI().substring("/api/epc/tn/".length());
        var actor = require(request, "epc-tn", action.equals("delete") ? "delete" : "write");
        verifyWrite(request, actor);
        var body = Http.body(request, json, 30_000_000);
        Object result;
        if (rockyNotices.active()) {
            if (action.equals("create")) {
                throw new ResponseStatusException(NOT_IMPLEMENTED, "Rocky TN 新增及目标维护尚未移植");
            }
            result = rockyNotices.maintainExisting(action, body);
        } else {
            result = epc.maintainNotice(action, body);
        }
        audit.operation(actor, request, "技术通告", switch (action) {
            case "create" -> "新增 TN";
            case "replace" -> "替换 TN";
            default -> "删除 TN";
        });
        return result;
    }

    @RequestMapping("/api/**")
    Object unported(HttpServletRequest request) throws IOException {
        signedIn(request);
        throw new ResponseStatusException(NOT_IMPLEMENTED, "该接口的 Java 移植尚未完成");
    }

    RoleSessions.Access require(HttpServletRequest request, String page, String operation) throws IOException {
        var access = signedIn(request);
        if (!permits(access, page, operation)) {
            throw new ResponseStatusException(FORBIDDEN, "角色无此操作权限");
        }
        return access;
    }

    static boolean permits(RoleSessions.Access access, String page, String operation) {
        return access.allows(page, page, operation);
    }

    RoleSessions.Access signedIn(HttpServletRequest request) throws IOException {
        var access = roles.access(request);
        if (access == null) {
            throw new ResponseStatusException(UNAUTHORIZED, "会话已过期，请返回本机管理");
        }
        return access;
    }

    void verifyWrite(HttpServletRequest request, RoleSessions.Access user) {
        roles.verifyOrigin(request);
        if (user.token().isEmpty() || !Http.same(user.token(), request.getHeader("X-Tool-Token"))) {
            throw new ResponseStatusException(FORBIDDEN, "请从本地地址刷新页面后操作");
        }
    }

    private JsonNode roleBody(HttpServletRequest request) throws IOException {
        roles.verifyOrigin(request);
        return Http.body(request, json, 65_536);
    }

    private ResponseEntity<?> sessionResponse(HttpServletRequest request, String value) {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, roleCookie(request, value, RoleSessions.SESSION_SECONDS)).build();
    }

    private String roleCookie(HttpServletRequest request, String value, long expires) {
        return Http.cookieHeader(RoleSessions.COOKIE, value, expires, roles.secure(request));
    }

    private RoleSessions.Access manager(HttpServletRequest request) throws IOException {
        var access = signedIn(request);
        if (!access.manager()) {
            throw new ResponseStatusException(FORBIDDEN, "无权访问权限配置");
        }
        return access;
    }

    private boolean canConfigure(RoleSessions.Access access) {
        return access.manager() && (access.admin() || !roles.rocky());
    }

    private RoleSessions.Access requireConfigManager(HttpServletRequest request) throws IOException {
        var actor = signedIn(request);
        if (!canConfigure(actor)) {
            throw new ResponseStatusException(FORBIDDEN, "无权访问权限配置");
        }
        return actor;
    }

    private RoleSessions.Access requireAdmin(HttpServletRequest request) throws IOException {
        var access = signedIn(request);
        if (!access.admin()) {
            throw new ResponseStatusException(FORBIDDEN, "仅本机系统管理员可操作");
        }
        return access;
    }

    private void localOperator(HttpServletRequest request) {
        roles.origin(request);
        if (!roles.directLocal(request)) {
            throw new ResponseStatusException(FORBIDDEN, "请从本地地址操作");
        }
    }

    private String scriptJson(Object object) throws IOException {
        return json.writeValueAsString(object).replace("<", "\\u003c");
    }
}
