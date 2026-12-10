package com.parts.planning;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

final class Http {
    private static final SecureRandom RANDOM = new SecureRandom();

    private Http() {}

    static ResponseEntity<?> asset(String folder, String file) throws IOException {
        var path = new ClassPathResource("ui/" + folder + "/" + file);
        if (!path.exists()) {
            throw new ResponseStatusException(NOT_FOUND, "页面不存在");
        }
        return binary(file.endsWith(".html") ? "text/html; charset=utf-8"
                : file.endsWith(".css") ? "text/css; charset=utf-8" : "text/javascript; charset=utf-8",
                path.getContentAsByteArray());
    }

    static String html(String folder, String name) throws IOException {
        return new ClassPathResource("ui/" + folder + "/" + name).getContentAsString(StandardCharsets.UTF_8);
    }

    static ResponseEntity<byte[]> binary(String type, byte[] bytes) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_TYPE, type).body(bytes);
    }

    static com.fasterxml.jackson.databind.JsonNode body(HttpServletRequest request,
            com.fasterxml.jackson.databind.ObjectMapper json, int limit) throws IOException {
        long length = request.getContentLengthLong();
        if (length <= 0 || length > limit) {
            throw new ResponseStatusException(PAYLOAD_TOO_LARGE, "请求正文大小无效");
        }
        var value = json.readTree(request.getInputStream().readNBytes((int) length));
        if (value == null || !value.isObject()) {
            throw new IllegalArgumentException("请求必须为 JSON 对象");
        }
        return value;
    }

    static String cookie(HttpServletRequest request, String name) {
        var values = request.getCookies();
        if (values != null) {
            for (var item : values) {
                if (item.getName().equals(name)) {
                    return item.getValue();
                }
            }
        }
        return "";
    }

    static String cookieHeader(String name, String value, long age, boolean secure) {
        return ResponseCookie.from(name, value).httpOnly(true).sameSite("Strict")
                .path("/").maxAge(age).secure(secure).build().toString();
    }

    static byte[] bytes(int length) {
        byte[] value = new byte[length];
        RANDOM.nextBytes(value);
        return value;
    }

    static String token() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(32));
    }

    static String hex(byte[] value) {
        return HexFormat.of().formatHex(value);
    }

    static String digest(String value) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static boolean same(String left, String right) {
        return left != null && right != null && MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, String> error(String message) {
        return Map.of("error", message);
    }
}
