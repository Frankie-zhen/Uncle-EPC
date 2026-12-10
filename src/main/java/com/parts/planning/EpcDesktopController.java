package com.parts.planning;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
@Profile("!h5 & !h5-owner")
class EpcDesktopController {
    private final MainController main;
    private final EpcCatalog epc;

    EpcDesktopController(MainController main, EpcCatalog epc) {
        this.main = main;
        this.epc = epc;
    }

    @GetMapping("/api/epc/sbom/state")
    Object bom(HttpServletRequest request) throws IOException {
        main.require(request, "epc-manual", "read");
        return epc.desktopBom();
    }

    @GetMapping({"/api/epc/sync-state", "/api/epc/snapshot"})
    Object sync(HttpServletRequest request) throws IOException {
        if (request.getRequestURI().endsWith("snapshot")) {
            if (!main.signedIn(request).admin()) {
                throw new ResponseStatusException(FORBIDDEN, "角色无此接口权限");
            }
        } else {
            main.require(request, "epc-manual", "read");
        }
        return epc.syncState();
    }

    @GetMapping("/api/epc/relations")
    Object relations(HttpServletRequest request) throws IOException {
        main.require(request, "epc-manual", "read");
        return epc.desktopRelations();
    }

    @GetMapping("/api/epc/directory")
    Object directory(HttpServletRequest request, @RequestParam(defaultValue = "") String product) throws IOException {
        requireEither(request, "epc-directory", "#directory-tab-visual", "#directory-tab-batch", "#directory-tab-excel");
        return epc.desktopDirectory(product);
    }

    @GetMapping("/api/epc/images/gallery")
    Object gallery(HttpServletRequest request, @RequestParam(defaultValue = "") String product,
            @RequestParam(defaultValue = "") String module) throws IOException {
        requireEither(request, "epc-images", "#image-tab-new", "#image-tab-query");
        return epc.desktopGallery(product, module);
    }

    @GetMapping("/api/epc/images/photo")
    ResponseEntity<?> photo(HttpServletRequest request, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String key) throws IOException {
        requireEither(request, "epc-images", "#image-tab-new", "#image-tab-query");
        try {
            var photo = epc.photo(kind, key, null);
            return Http.binary(photo.mime(), photo.content());
        } catch (IllegalArgumentException failure) {
            throw new ResponseStatusException(NOT_FOUND, "照片不存在");
        }
    }

    @GetMapping("/api/epc/faults/manual")
    Object faults(HttpServletRequest request, @RequestParam Map<String, String> query) throws IOException {
        requireEither(request, "epc-faults", "#fault-index-tab", "#fault-new-tab", "#fault-edit-tab");
        return epc.desktopFaults(text(query, "product"), text(query, "module"), text(query, "sku"), text(query, "code"));
    }

    @GetMapping("/api/epc/faults/manual-materials")
    Object materials(HttpServletRequest request, @RequestParam Map<String, String> query) throws IOException {
        requireEither(request, "epc-faults", "#fault-index-tab", "#fault-new-tab", "#fault-edit-tab");
        return epc.desktopFaultMaterials(text(query, "product"), text(query, "code"));
    }

    private void requireEither(HttpServletRequest request, String page, String... tabs) throws IOException {
        var actor = main.signedIn(request);
        if (MainController.permits(actor, "epc-manual", "read")) {
            return;
        }
        for (String tab : tabs) {
            if (actor.allows(page, tab, "read")) {
                return;
            }
        }
        throw new ResponseStatusException(FORBIDDEN, "角色无此接口权限");
    }

    private static String text(Map<String, String> query, String key) {
        return query.getOrDefault(key, "").strip();
    }
}
