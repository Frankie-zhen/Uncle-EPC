package com.parts.planning;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("h5 & !h5-owner")
class H5ViewerController {
    private final H5Access access;
    private final EpcCatalog catalog;
    private final ObjectMapper json;

    H5ViewerController(H5Access access, EpcCatalog catalog, ObjectMapper json) {
        this.access = access;
        this.catalog = catalog;
        this.json = json;
    }

    @GetMapping("/")
    ResponseEntity<?> landing(HttpServletRequest request) throws IOException {
        if (!Http.cookie(request, H5Access.COOKIE).isEmpty()) {
            try {
                access.observe(authorize(request), device(request), true, "");
            } catch (ResponseStatusException error) {
                if (error.getStatusCode() != FORBIDDEN) {
                    throw error;
                }
            }
        }
        return Http.asset("h5", "index.html");
    }

    @GetMapping({"/app.js", "/style.css", "/epc-cart.js", "/epc-cart.css"})
    ResponseEntity<?> assets(HttpServletRequest request) throws IOException {
        String file = request.getRequestURI().substring(1);
        return Http.asset(file.startsWith("epc-cart.") ? "main" : "h5", file);
    }

    @PostMapping(value = "/api/session", consumes = "application/json")
    ResponseEntity<?> session(HttpServletRequest request) throws IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.equals("http://" + request.getHeader("Host"))) {
            throw H5Access.denied("请从图册页面提交访问登记");
        }
        var result = access.authenticate(Http.body(request, json, 4096), ip(request));
        access.observe(result.access(), device(request), true, "");
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE,
                Http.cookieHeader(H5Access.COOKIE, result.token(), result.age(), false)).body(Map.of("active", true));
    }

    @GetMapping("/api/status")
    Object status(HttpServletRequest request) {
        return Map.of("active", true, "products", authorize(request).products(), "revision", access.revision());
    }

    @GetMapping("/api/models")
    Object models(HttpServletRequest request) {
        var grant = authorize(request);
        access.observe(grant, device(request), false, "");
        return catalog.models(grant.products());
    }

    @GetMapping("/api/product")
    Object product(HttpServletRequest request, @RequestParam(defaultValue = "") String product) {
        var grant = authorize(request);
        if (!grant.products().contains(product)) {
            throw H5Access.denied("此邀请码无权访问该机型");
        }
        var result = catalog.product(product, false);
        access.observe(grant, device(request), false, product);
        return result;
    }

    @GetMapping("/api/photo")
    ResponseEntity<?> photo(HttpServletRequest request, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String key) {
        var result = catalog.photo(kind, key, authorize(request).products());
        return Http.binary(result.mime(), result.content());
    }

    private H5Access.Access authorize(HttpServletRequest request) {
        return access.authorize(Http.cookie(request, H5Access.COOKIE), ip(request));
    }

    private static String ip(HttpServletRequest request) {
        if (!H5Headers.loopbackHost(request)) {
            throw H5Access.denied("无法确认访问 IP，请使用标准版 H5 本机地址");
        }
        return request.getRemoteAddr();
    }

    private static String device(HttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        if (userAgent == null) {
            userAgent = "";
        }
        String ua = userAgent;
        String device = List.of("iPhone", "iPad", "Android", "Windows", "Macintosh", "Linux").stream()
                .filter(ua::contains).findFirst().orElse("其他设备");
        String browser = ua.contains("Edg/") ? "Edge" : List.of("Firefox", "Chrome", "Safari").stream()
                .filter(name -> ua.contains(name + "/")).findFirst().orElse("其他浏览器");
        return device + " / " + browser;
    }
}
