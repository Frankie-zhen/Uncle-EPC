package com.parts.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("h5-owner & !h5")
class H5OwnerController {
    private final H5Access access;
    private final ObjectMapper json;
    private final String token = Http.token();

    H5OwnerController(H5Access access, ObjectMapper json) {
        this.access = access;
        this.json = json;
    }

    @GetMapping("/")
    ResponseEntity<?> home(HttpServletRequest request) throws IOException {
        ownerHost(request);
        String page = Http.html("h5", "owner.html").replace("__OWNER_TOKEN__", token);
        return Http.binary("text/html; charset=utf-8", page.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @GetMapping({"/owner.js", "/style.css"})
    ResponseEntity<?> assets(HttpServletRequest request) throws IOException {
        ownerHost(request);
        return Http.asset("h5", request.getRequestURI().substring(1));
    }

    @GetMapping("/api/owner")
    Object state(HttpServletRequest request) {
        verify(request, false);
        return access.ownerState();
    }

    @PostMapping(value = "/api/owner", consumes = "application/json")
    Object action(HttpServletRequest request) throws IOException {
        verify(request, true);
        return access.action(Http.body(request, json, 4096));
    }

    private void verify(HttpServletRequest request, boolean write) {
        ownerHost(request);
        if (!Http.same(request.getHeader("X-Owner-Token"), token)
                || write && !("http://" + request.getHeader("Host")).equals(request.getHeader("Origin"))) {
            throw H5Access.denied("管理验证失败");
        }
    }

    private static void ownerHost(HttpServletRequest request) {
        if (!request.getRemoteAddr().equals("127.0.0.1") || !H5Headers.loopbackHost(request)
                || RoleSessions.hasProxyHeader(request)
                || "cross-site".equals(request.getHeader("Sec-Fetch-Site"))) {
            throw H5Access.denied("仅本机管理");
        }
    }
}
