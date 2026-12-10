package com.parts.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "planning.migrate=true")
@ActiveProfiles("h5")
@EnabledIfEnvironmentVariable(named = "PLANNING_JAVA_DB_URL", matches = ".+")
class H5IntegrationTest {
    private static final String PRODUCT = "JAVA-H5-ONE";
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired H5Access access;
    @Autowired ObjectMapper json;

    @Test
    void enforcesInviteScopeIpLimitAndRevocationAndRefreshesProjection() throws Exception {
        jdbc.update("DELETE FROM masterdata.sbom_records WHERE product IN ('JAVA-H5-ONE','JAVA-H5-TWO')");
        jdbc.update("""
                INSERT INTO masterdata.sbom_records (id,product,product_name,version,variant,batch,ecn,lines,current)
                VALUES (990001,'JAVA-H5-ONE','示例机型','A','','JAVA-BATCH-1','','[{"sku":"H5-01","quantity":1,"module":"模块1；模块2"}]',1),
                       (990002,'JAVA-H5-TWO','隐藏机型','A','','JAVA-BATCH-2','','[{"sku":"H5-02","quantity":1,"module":""}]',1)
                """);
        jdbc.update("""
                INSERT INTO epc.epc_photos (kind,photo_key,status,mime,content)
                VALUES ('part','H5-02','photo','image/png',decode('0102','hex'))
                ON CONFLICT (kind,photo_key) DO UPDATE SET content=excluded.content
                """);
        access.action(json.valueToTree(Map.of("action", "toggle", "enabled", true)));
        var refresh = access.action(json.valueToTree(Map.of("action", "refresh")));
        assertThat(refresh).containsKey("refresh");
        assertThat(get("/api/models", "").statusCode()).isEqualTo(403);
        var invitation = access.action(json.valueToTree(Map.of("action", "create", "label", "测试邀请码",
                "max_ips", 1, "products", java.util.List.of(PRODUCT))));
        String code = (String) invitation.get("code");
        var authenticate = HttpRequest.newBuilder(URI.create(origin() + "/api/session")).header("Origin", origin())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("code", code, "employee", "TEST01")))).build();
        var accepted = CLIENT.send(authenticate, HttpResponse.BodyHandlers.ofString());
        assertThat(accepted.statusCode()).isEqualTo(200);
        String cookie = accepted.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        assertThat(get("/api/models", cookie).body()).contains(PRODUCT).doesNotContain("JAVA-H5-TWO");
        var product = json.readTree(get("/api/product?product=" + PRODUCT, cookie).body());
        assertThat(product.toString()).contains("模块1", "模块2").doesNotContain("JAVA-BATCH-1");
        assertThat(product.path("records").get(0).has("batch")).isFalse();
        assertThat(get("/api/photo?kind=part&key=H5-02", cookie).statusCode()).isEqualTo(403);
        assertThat(get("/api/product?product=JAVA-H5-TWO", cookie).statusCode()).isEqualTo(403);
        assertThatThrownBy(() -> access.authenticate(json.valueToTree(Map.of("code", code, "employee", "TEST02")), "192.0.2.10"))
                .hasMessageContaining("IP 名额已用完");
        String id = jdbc.queryForObject("""
                SELECT id FROM standard_epc_h5_access.invitation_codes WHERE digest=?
                """, String.class, Http.digest(code.replace("-", "")));
        access.action(json.valueToTree(Map.of("action", "revoke", "id", id)));
        assertThat(get("/api/status", cookie).statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin() + path));
        if (!cookie.isEmpty()) {
            request.header("Cookie", cookie);
        }
        return CLIENT.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private String origin() {
        return "http://127.0.0.1:" + port;
    }
}
