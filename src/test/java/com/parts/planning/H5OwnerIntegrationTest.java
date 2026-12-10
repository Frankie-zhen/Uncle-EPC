package com.parts.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "planning.migrate=true")
@ActiveProfiles("h5-owner")
@EnabledIfEnvironmentVariable(named = "PLANNING_JAVA_DB_URL", matches = ".+")
class H5OwnerIntegrationTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;

    @Test
    void ownerIsLocalAndRequiresTokenAndMatchingOrigin() throws Exception {
        var client = HttpClient.newHttpClient();
        String origin = "http://127.0.0.1:" + port;
        var home = URI.create(origin + "/");
        var tokenEndpoint = URI.create(origin + "/owner-token");
        var admin = URI.create(origin + "/api/owner");

        assertThat(client.send(HttpRequest.newBuilder(home).header("X-Forwarded-Proto", "https").GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(client.send(HttpRequest.newBuilder(home).header("X-Forwarded-For", "192.0.2.10").GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(client.send(HttpRequest.newBuilder(tokenEndpoint).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
        assertThat(client.send(HttpRequest.newBuilder(admin).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);

        var homeResponse = client.send(HttpRequest.newBuilder(home).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(homeResponse.statusCode()).isEqualTo(200);
        var matcher = Pattern.compile("<meta name=\"owner-token\" content=\"([^\"]+)\">").matcher(homeResponse.body());
        assertThat(matcher.find()).isTrue();
        String key = matcher.group(1);
        assertThat(client.send(HttpRequest.newBuilder(admin).header("X-Owner-Token", key).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body()).contains("invites", "models");
        var body = HttpRequest.BodyPublishers.ofString("{\"action\":\"toggle\",\"enabled\":true}");
        assertThat(client.send(HttpRequest.newBuilder(admin).header("X-Owner-Token", key)
                        .header("Content-Type", "application/json").header("Origin", "https://example.com").POST(body).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        assertThat(client.send(HttpRequest.newBuilder(admin).header("X-Owner-Token", key)
                        .header("Content-Type", "application/json").header("Origin", origin).POST(body).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }
}
