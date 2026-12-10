package com.parts.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoleSessionTest {
    private static final String FIXTURE_PASSWORD = "synthetic-令牌-2026";
    private final ObjectMapper json = new ObjectMapper();
    private Path file;
    private RoleSessions sessions;

    @BeforeEach
    void rolesFile() throws Exception {
        file = Files.createTempFile("java-roles-", ".json");
        Files.writeString(file, """
                {"version":2,"users":{"admin":{}},"groups":{},"bindings":{},"content":{}}
                """);
        var dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("Database unavailable in this unit test"));
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(dataSource);
        sessions = new RoleSessions(json, jdbc, file.toString(), "https://planning.example");
    }

    @AfterEach
    void deleteRolesFile() throws Exception {
        if (sessions != null) {
            sessions.stopAuditWriter();
        }
        Files.deleteIfExists(file);
    }

    @Test
    void loopbackWithoutCookieIsNotAdmin() throws Exception {
        var local = request();
        assertThat(sessions.directLocal(local)).isTrue();
        assertThat(sessions.access(local)).isNull();
        var blank = request();
        blank.setCookies(new Cookie(RoleSessions.COOKIE, ""));
        assertThat(sessions.access(blank)).isNull();
        var unknown = request();
        unknown.setCookies(new Cookie(RoleSessions.COOKIE, "not-a-session"));
        assertThat(sessions.access(unknown)).isNull();
        var remote = request();
        remote.setRemoteAddr("192.0.2.10");
        assertThat(sessions.directLocal(remote)).isFalse();
        assertThat(sessions.access(remote)).isNull();
        for (String header : java.util.List.of("X-Forwarded-For", "X-Forwarded-Host", "X-Real-IP", "Forwarded")) {
            var proxied = request();
            proxied.addHeader(header, "192.0.2.10");
            assertThat(sessions.directLocal(proxied)).isFalse();
            assertStatus(403, () -> sessions.access(proxied));
        }
        assertThat(sessions.access(local)).isNull();
    }

    @Test
    void localAdminIsPasswordlessAndInitialSetupDoesNotSignIn() throws Exception {
        var local = request();
        assertThat(sessions.adminPasswordConfigured()).isFalse();
        String localToken = sessions.login(local, body("admin", null));
        assertThat(localToken).isNotBlank();
        String issuedToken = sessions.issueLocalAdmin(local);
        assertThat(issuedToken).isNotBlank();
        assertThat(sessions.access(local)).isNull();

        var remote = request();
        remote.setRemoteAddr("192.0.2.10");
        assertStatus(403, () -> sessions.establishAdminPassword(remote, body("admin", FIXTURE_PASSWORD)));
        assertStatus(403, () -> sessions.issueLocalAdmin(remote));
        assertThatThrownBy(() -> sessions.establishAdminPassword(local, body("admin", "short")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(sessions.adminPasswordConfigured()).isFalse();

        sessions.establishAdminPassword(local, body("admin", FIXTURE_PASSWORD));
        assertThat(sessions.adminPasswordConfigured()).isTrue();
        assertThat(sessions.access(local)).isNull();
        assertStatus(403, () -> sessions.establishAdminPassword(local, body("admin", FIXTURE_PASSWORD)));

        String token = sessions.login(local, body("admin", null));
        assertThat(token).isNotBlank();
        var signedIn = request();
        signedIn.setCookies(new Cookie(RoleSessions.COOKIE, token));
        var access = sessions.access(signedIn);
        assertThat(access).isNotNull();
        assertThat(access.admin()).isTrue();
        assertThat(access.username()).isEqualTo("admin");
        assertThat(access.token()).isNotBlank();
        assertThat(sessions.access(request())).isNull();

        var forwarded = request("https://planning.example");
        forwarded.addHeader("X-Forwarded-Proto", "https");
        forwarded.addHeader("X-Forwarded-Host", "planning.example");
        forwarded.setCookies(new Cookie(RoleSessions.COOKIE, token));
        assertThat(sessions.directLocal(forwarded)).isFalse();
        assertThat(sessions.access(forwarded)).isNull();
        assertStatus(401, () -> sessions.login(forwarded, body("admin", FIXTURE_PASSWORD)));
        var incomplete = request();
        incomplete.addHeader("X-Forwarded-Proto", "https");
        incomplete.setCookies(new Cookie(RoleSessions.COOKIE, token));
        assertThat(sessions.directLocal(incomplete)).isFalse();
        assertStatus(403, () -> sessions.access(incomplete));
        var crossSite = request();
        crossSite.addHeader("Sec-Fetch-Site", "cross-site");
        assertThat(sessions.directLocal(crossSite)).isFalse();
        assertStatus(401, () -> sessions.login(crossSite, body("admin", FIXTURE_PASSWORD)));
    }

    private JsonNode body(String username, String password) {
        var body = json.createObjectNode().put("username", username);
        if (password != null) {
            body.put("password", password);
        }
        return body;
    }

    private static MockHttpServletRequest request() {
        return request("http://127.0.0.1:8110");
    }

    private static MockHttpServletRequest request(String origin) {
        var request = new MockHttpServletRequest("GET", "/");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalPort(8110);
        request.addHeader("Host", "127.0.0.1:8110");
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        return request;
    }

    private static void assertStatus(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(status));
    }
}
