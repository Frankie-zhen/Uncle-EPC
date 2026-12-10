package com.parts.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "planning.migrate=true")
@EnabledIfEnvironmentVariable(named = "PLANNING_JAVA_DB_URL", matches = ".+")
class MainIntegrationTest {
    private static final String SIGNED_OUT = "planning_network_role=signed-out";
    private static final String FIXTURE_PASSWORD = "synthetic-令牌-2026";
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ACTOR = "epc-reader";
    private static final String DENIED_ACTOR = "epc-denied";
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void roles(DynamicPropertyRegistry registry) throws Exception {
        Path file = Files.createTempFile("epc-roles-", ".json");
        file.toFile().deleteOnExit();
        String[] adminPassword = passwordRecord(FIXTURE_PASSWORD);
        Files.writeString(file, """
                {"version":2,"users":{"admin":{"salt":"%s","hash":"%s"},"epc-reader":{},"epc-denied":{},"9864101":{}},
                 "groups":{},"bindings":{"epc-reader":"TS","epc-denied":"planning","9864101":"superuser"},
                 "content":{"TS":{"epc-manual":["read"]},"planning":{}}}
                """.formatted(adminPassword[0], adminPassword[1]));
        registry.add("planning.roles-file", file::toString);
    }

    @Test
    void networkRegistrationUsesNetworkUsernameAndDuplicateRules() throws Exception {
        var input = Map.of("username", "java-network-new", "identity", "合成测试", "password", "synthetic-2026");
        assertThat(post("/roles/apply", SIGNED_OUT, "", input).statusCode()).isEqualTo(201);
        assertThat(post("/roles/apply", SIGNED_OUT, "", input).statusCode()).isEqualTo(400);
        assertThat(post("/roles/apply", SIGNED_OUT, "", Map.of("username", "9864101",
                "identity", "合成测试", "password", "synthetic-2026")).statusCode()).isEqualTo(400);
    }

    @Test
    void networkSuperuserMayConfigureEpcRolesAndPreview() throws Exception {
        String admin = adminCookie();
        String password = "synthetic-superuser-2026";
        assertThat(post("/roles/account-password", admin, "", Map.of(
                "account", "9864101", "password", password)).statusCode()).isEqualTo(200);
        var login = post("/roles/login", SIGNED_OUT, "", Map.of(
                "username", "9864101", "password", password));
        assertThat(login.statusCode()).isEqualTo(204);
        String superuser = cookie(login);

        var identity = json.readTree(get("/roles/me", superuser).body());
        assertThat(identity.path("manageConfig").asBoolean()).isTrue();
        assertThat(identity.path("viewPersonnelLogs").asBoolean()).isTrue();
        assertThat(get("/api/personnel-audit/logins", superuser).statusCode()).isEqualTo(200);
        assertThat(get("/roles", superuser).statusCode()).isEqualTo(200);
        var roleConfig = json.readTree(get("/roles/config", superuser).body());
        assertThat(roleConfig.toString()).contains("epc-manual").doesNotContain("forecast-workbench", "customers");
        assertThat(post("/roles/config", superuser, "", Map.of(
                "role", "superuser", "policy", Map.of())).statusCode()).isEqualTo(403);
        assertThat(post("/roles/preview", superuser, "", Map.of("role", "TS")).statusCode()).isEqualTo(204);
        assertThat(get("/roles/config", admin).statusCode()).isEqualTo(200);
    }

    @Test
    void loginDoesNotWaitForAuditTableLock() throws Exception {
        try (var connection = dataSource.getConnection(); var sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            sql.execute("LOCK TABLE personnel_audit.login_log IN ACCESS EXCLUSIVE MODE");
            try {
                var login = request("/roles/login", SIGNED_OUT).timeout(java.time.Duration.ofSeconds(2))
                        .header("Origin", origin()).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                                Map.of("username", "admin", "password", FIXTURE_PASSWORD)))).build();
                assertThat(CLIENT.send(login, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void localLoginRolePolicyPcH5AndEpcNotice() throws Exception {
        var health = get("/api/health", "");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(json.readTree(health.body())).isEqualTo(json.valueToTree(Map.of(
                "service", "planning-tool", "status", "ok")));
        assertThat(get("/api/epc/sbom/state", SIGNED_OUT).statusCode()).isEqualTo(401);
        assertThat(get("/roles/me", "").statusCode()).isEqualTo(401);
        var anonymous = get("/", "");
        assertThat(anonymous.statusCode()).isEqualTo(200);
        assertThat(anonymous.body()).contains("登录").doesNotContain("退出登录");
        assertThat(anonymous.headers().firstValue("Set-Cookie")).isEmpty();
        var proxiedHealth = CLIENT.send(request("/api/health", "").header("X-Forwarded-For", "192.0.2.10").GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(proxiedHealth.statusCode()).isEqualTo(403);
        var localAdmin = get("/roles/local-admin", "");
        assertThat(localAdmin.statusCode()).isEqualTo(200);
        assertThat(localAdmin.body()).contains("主机管理员");
        assertThat(localAdmin.headers().firstValue("Set-Cookie")).isEmpty();
        var localAdminPost = post("/roles/local-admin", "", "", Map.of());
        assertThat(localAdminPost.statusCode()).isEqualTo(303);
        assertThat(localAdminPost.headers().firstValue("Location").orElseThrow()).isEqualTo("/");
        String localAdminCookie = cookie(localAdminPost);
        assertThat(get("/roles/me", localAdminCookie).statusCode()).isEqualTo(200);
        assertThat(get("/roles/admin-password", "").body()).contains("\"configured\":true");
        assertThat(post("/roles/admin-password", "", "", Map.of("password", "x")).statusCode()).isEqualTo(403);
        var localPasswordless = post("/roles/login", "", "", Map.of("username", "admin"));
        assertThat(localPasswordless.statusCode()).isEqualTo(204);
        String cookie = adminCookie();
        var local = get("/", cookie);
        assertThat(local.statusCode()).isEqualTo(200);
        assertThat(local.body()).contains("权限配置", "退出登录", "电子备件手册").doesNotContain("__TOKEN__");
        var tokens = Pattern.compile("[a-f0-9]{64}").matcher(local.body());
        assertThat(tokens.find()).isTrue();
        String token = tokens.group();

        assertThat(post("/roles/account-password", cookie, "", Map.of("account", ACTOR,
                "password", FIXTURE_PASSWORD)).statusCode()).isEqualTo(200);
        assertThat(post("/roles/account-password", cookie, "", Map.of("account", DENIED_ACTOR,
                "password", FIXTURE_PASSWORD)).statusCode()).isEqualTo(200);
        assertThat(post("/roles/login", SIGNED_OUT, "", Map.of("username", ACTOR,
                "password", "wrong")).statusCode()).isEqualTo(401);

        var readerLogin = post("/roles/login", SIGNED_OUT, "", Map.of("username", ACTOR, "password", FIXTURE_PASSWORD));
        assertThat(readerLogin.statusCode()).isEqualTo(204);
        String reader = cookie(readerLogin);
        assertThat(get("/epc-h5/", reader).statusCode()).isEqualTo(200);
        assertThat(get("/epc-h5/api/models", reader).statusCode()).isEqualTo(200);
        assertThat(get("/api/epc/tn/manage?product=JAVA-MODEL", reader).statusCode()).isEqualTo(403);
        assertThat(get("/api/personnel-audit/logins", reader).statusCode()).isEqualTo(403);

        var deniedLogin = post("/roles/login", SIGNED_OUT, "", Map.of("username", DENIED_ACTOR, "password", FIXTURE_PASSWORD));
        assertThat(deniedLogin.statusCode()).isEqualTo(204);
        String denied = cookie(deniedLogin);
        assertThat(get("/epc-h5/api/models", denied).statusCode()).isEqualTo(403);

        await().untilAsserted(() ->
                assertThat(get("/api/personnel-audit/logins?outcome=success", cookie).body()).contains(ACTOR));
        assertThat(post("/roles/logout", reader, "", Map.of()).statusCode()).isEqualTo(204);
        assertThat(get("/roles/me", reader).statusCode()).isEqualTo(401);

        jdbc.update("DELETE FROM epc.epc_tn WHERE product='JAVA-MODEL'");
        String pdf = Base64.getEncoder().encodeToString("%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8));
        var notice = Map.of("product", "JAVA-MODEL", "code", "TN-JAVA", "title", "测试 PDF", "content", pdf);
        assertThat(post("/api/epc/tn/create", cookie, "", notice).statusCode()).isEqualTo(403);
        assertThat(post("/api/epc/tn/create", cookie, token, notice).statusCode()).isEqualTo(200);
        assertThat(post("/api/epc/tn/create", cookie, token, notice).statusCode()).isEqualTo(400);
        assertThat(get("/epc-h5/api/tn?product=JAVA-MODEL", cookie).body()).contains("TN-JAVA");
        assertThat(get("/epc-h5/api/tn-pdf?product=JAVA-MODEL&code=TN-JAVA", cookie).body()).startsWith("%PDF-");
        assertThat(post("/api/epc/tn/delete", cookie, token, Map.of("product", "JAVA-MODEL", "code", "TN-JAVA")).statusCode())
                .isEqualTo(200);
    }

    @Test
    void desktopManualReadsCatalogAndFaultsWithScopedFields() throws Exception {
        jdbc.update("""
                INSERT INTO epc.epc_product_catalog (product,product_name,payload)
                VALUES ('JAVA-DESKTOP','桌面图册示例','{"modules":["示例模块"]}')
                ON CONFLICT (product) DO NOTHING
                """);
        jdbc.update("DELETE FROM epc.epc_faults WHERE product='JAVA-DESKTOP'");
        jdbc.update("""
                INSERT INTO epc.epc_faults (product,module,codes,symptom,cause,checks,materials)
                VALUES ('JAVA-DESKTOP','示例模块','E01；E02','内部描述','原因','检查','["MAT-JAVA"]')
                """);
        String cookie = adminCookie();
        JsonNode bom = json.readTree(get("/api/epc/sbom/state", cookie).body());
        assertThat(bom.path("rows").findValuesAsText("product")).contains("JAVA-DESKTOP");
        JsonNode directory = json.readTree(get("/api/epc/directory?product=JAVA-DESKTOP", cookie).body());
        assertThat(directory.path("revision").asInt()).isZero();
        assertThat(directory.path("nodes").isArray()).isTrue();
        assertThat(get("/api/epc/faults/manual?product=JAVA-DESKTOP&code=e02", cookie).body())
                .contains("原因", "检查").doesNotContain("内部描述", "MAT-JAVA");
        assertThat(get("/api/epc/faults/manual-materials?product=JAVA-DESKTOP&code=e02", cookie).body())
                .contains("MAT-JAVA");
        assertThat(get("/api/epc/images/photo?kind=model&key=NOT-A-PHOTO", cookie).statusCode()).isEqualTo(404);
    }

    @Test
    void initializesOnceAndKeepsEpcOnlySchemasStable() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.planning_java_migrations", Long.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.schemata WHERE schema_name IN ('epc','masterdata','standard_epc_h5_access','personnel_audit')",
                Long.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.schemata WHERE schema_name IN ('customer','inventory','planning','hisdmd')",
                Long.class)).isZero();
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        return CLIENT.send(request(path, cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String cookie, String token, Object value) throws Exception {
        var request = request(path, cookie).header("Origin", origin()).header("Content-Type", "application/json");
        if (!token.isEmpty()) {
            request.header("X-Tool-Token", token);
        }
        return CLIENT.send(request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(value))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String cookie) {
        var builder = HttpRequest.newBuilder(URI.create(origin() + path));
        return cookie.isEmpty() ? builder : builder.header("Cookie", cookie);
    }

    private String adminCookie() throws Exception {
        var login = post("/roles/login", "", "", Map.of("username", "admin", "password", FIXTURE_PASSWORD));
        assertThat(login.statusCode()).isEqualTo(204);
        return cookie(login);
    }

    private String origin() {
        return "http://127.0.0.1:" + port;
    }

    private static String[] passwordRecord(String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String saltHex = HexFormat.of().formatHex(salt);
        var spec = new PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        try {
            byte[] digest = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new String[] {saltHex, HexFormat.of().formatHex(digest)};
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        } finally {
            spec.clearPassword();
        }
    }

    private static String cookie(HttpResponse<?> response) {
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }
}
