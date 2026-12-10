package com.parts.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
class EpcCatalog {
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    EpcCatalog(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    record Photo(String mime, byte[] content) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String, Object>> models(Set<String> scope) {
        Set<String> photos = new HashSet<>(jdbc.queryForList(
                "SELECT photo_key FROM epc.epc_photos WHERE kind='model' AND status='photo'", String.class));
        Map<String, Map<String, Object>> models = new TreeMap<>();
        jdbc.queryForList("""
                SELECT product, max(product_name) AS name, count(*) AS versions
                FROM epc.sbom_records WHERE current=1 GROUP BY product
                """).forEach(row -> {
            String product = (String) row.get("product");
            row.put("photo", photos.contains(product));
            models.put(product, row);
        });
        jdbc.queryForList("SELECT product,product_name FROM epc.epc_product_catalog").forEach(row -> {
            String product = (String) row.get("product");
            models.putIfAbsent(product, Map.of("product", product, "name", row.get("product_name"),
                    "versions", 0, "photo", photos.contains(product), "catalog_only", true));
        });
        return models.entrySet().stream().filter(row -> scope == null || scope.contains(row.getKey()))
                .map(Map.Entry::getValue).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> product(String product, boolean pc) {
        if (product.isBlank()) {
            throw new IllegalArgumentException("请选择有效机型");
        }
        var records = new ArrayList<>(jdbc.queryForList("""
                SELECT product, product_name, version, variant, ecn, lines
                FROM epc.sbom_records WHERE product=? AND current=1 ORDER BY id DESC
                """, product));
        var catalogs = jdbc.queryForList("""
                SELECT product_name, payload FROM epc.epc_product_catalog WHERE product=?
                """, product);
        JsonNode modules = catalogs.isEmpty() ? null : tree((String) catalogs.getFirst().get("payload")).path("modules");
        if (records.isEmpty()) {
            if (catalogs.isEmpty()) {
                throw new IllegalArgumentException("机型不存在");
            }
            records.add(new LinkedHashMap<>(Map.of("product", product, "product_name", catalogs.getFirst().get("product_name"),
                    "version", "目录初始化", "variant", "", "ecn", "", "lines", "[]", "catalog_only", true)));
        }
        var bySku = overrides(product);
        Set<String> skus = new HashSet<>();
        for (var record : records) {
            if (modules != null) {
                record.put("module_catalog", modules.isMissingNode() ? json.createArrayNode() : modules);
            }
            var lines = json.createArrayNode();
            for (JsonNode item : tree((String) record.get("lines"))) {
                if (active(item)) {
                    String sku = item.path("sku").asText();
                    skus.add(sku);
                    assign(lines, (ObjectNode) item, bySku.get(sku));
                }
            }
            record.put("lines", lines);
        }
        var nodes = firstArray("SELECT payload FROM epc.epc_directories WHERE product=?", product);
        var faults = jdbc.queryForList("SELECT * FROM epc.epc_faults WHERE product=? OR product='' ORDER BY id", product)
                .stream().map(row -> fault(row, pc)).toList();
        var relations = json.createArrayNode();
        for (String raw : jdbc.queryForList("SELECT payload FROM epc.replacement_relations ORDER BY position", String.class)) {
            var row = tree(raw);
            if (skus.contains(row.path("a").asText()) || skus.contains(row.path("b").asText())) {
                var projected = relations.addObject();
                for (String field : List.of("a", "b", "type", "condition", "note", "scope",
                        "effective_status", "effective_at", "companions")) {
                    projected.set(field, row.get(field));
                }
            }
        }
        var photos = new ArrayList<Map<String, String>>();
        for (var row : jdbc.queryForList("SELECT kind, photo_key FROM epc.epc_photos WHERE status='photo'")) {
            String kind = (String) row.get("kind");
            String key = (String) row.get("photo_key");
            if (kind.equals("model") && key.equals(product) || kind.equals("part") && skus.contains(key)
                    || kind.equals("module") && moduleProduct(key).equals(product)) {
                photos.add(Map.of("kind", kind, "key", key));
            }
        }
        return Map.of("records", records, "nodes", nodes, "faults", faults, "relations", relations, "photos", photos);
    }

    private Map<String, List<JsonNode>> overrides(String product) {
        var bySku = new LinkedHashMap<String, List<JsonNode>>();
        for (JsonNode row : firstArray("SELECT payload FROM epc.epc_module_mappings WHERE product=?", product)) {
            bySku.computeIfAbsent(row.path("sku").asText(), key -> new ArrayList<>()).add(row);
        }
        return bySku;
    }

    private Map<String, Object> fault(Map<String, Object> row, boolean pc) {
        if (pc) {
            row.keySet().retainAll(Set.of("codes", "cause", "checks"));
            row.put("materials", List.of());
        } else {
            row.keySet().removeAll(Set.of("source_file", "source_sheet", "source_row"));
            row.put("materials", tree((String) row.get("materials")));
            if (row.get("updated_at") instanceof Timestamp timestamp) {
                row.put("updated_at", localTime(timestamp));
            }
        }
        return row;
    }

    private void assign(com.fasterxml.jackson.databind.node.ArrayNode output, ObjectNode item, List<JsonNode> overrides) {
        String original = item.path("module").asText("").strip();
        if (overrides != null) {
            for (JsonNode override : overrides) {
                var copy = item.deepCopy().put("module", override.path("module").asText()).put("original_module", original);
                var source = copy.putObject("manual_source");
                for (String field : List.of("document", "section", "page")) {
                    source.set(field, override.has(field) ? override.get(field) : json.getNodeFactory().textNode(""));
                }
                output.add(copy);
            }
            return;
        }
        var names = new LinkedHashSet<>(Arrays.stream(original.split("[;；]")).map(String::strip)
                .filter(name -> !name.isEmpty()).toList());
        if (names.isEmpty()) {
            names.add("未分类");
        }
        names.forEach(module -> output.add(item.deepCopy().put("module", module).put("original_module", original)));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Photo photo(String kind, String key, Set<String> scope) {
        if (scope != null) {
            boolean allowed = switch (kind) {
                case "model" -> scope.contains(key);
                case "module" -> scope.contains(moduleProduct(key));
                case "part" -> containsPart(scope, key);
                default -> false;
            };
            if (!allowed) {
                throw new ResponseStatusException(FORBIDDEN, "此邀请码无权访问该机型或图片");
            }
        }
        var photos = jdbc.query("""
                SELECT mime, content FROM epc.epc_photos WHERE kind=? AND photo_key=? AND status='photo'
                """, (row, n) -> new Photo(row.getString(1), row.getBytes(2)), kind, key);
        if (photos.isEmpty() || photos.getFirst().mime() == null || !IMAGE_TYPES.contains(photos.getFirst().mime())
                || photos.getFirst().content() == null) {
            throw new IllegalArgumentException("图片不存在");
        }
        return photos.getFirst();
    }

    private boolean containsPart(Set<String> scope, String key) {
        if (scope.isEmpty()) {
            return false;
        }
        var sql = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM epc.sbom_records records,
                        LATERAL jsonb_array_elements(records.lines::jsonb) line
                    WHERE records.current=1 AND records.product IN (:scope)
                        AND line->>'sku'=:sku AND coalesce(line->>'status','') NOT IN ('停用','已移出'))
                """, Map.of("scope", scope, "sku", key), Boolean.class));
    }

    private String moduleProduct(String key) {
        try {
            var node = json.readTree(key);
            return node != null && node.isArray() && (node.size() == 2 || node.size() == 3)
                    ? node.get(0).asText("") : "";
        } catch (JsonProcessingException failure) {
            return "";
        }
    }

    Object notices(String product) {
        if (product.isBlank()) {
            throw new IllegalArgumentException("请指定机型和所需的 TN 编码");
        }
        return Map.of("rows", jdbc.queryForList("SELECT code,title FROM epc.epc_tn WHERE product=? ORDER BY code", product));
    }

    byte[] noticePdf(String product, String code) {
        if (product.isBlank() || code.isBlank()) {
            throw new IllegalArgumentException("请指定机型和所需的 TN 编码");
        }
        var rows = jdbc.query("SELECT content FROM epc.epc_tn WHERE product=? AND code=?",
                (row, n) -> row.getBytes(1), product, code);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND, "该机型的 TN PDF 不存在");
        }
        return rows.getFirst();
    }

    Object maintainNotice(String action, JsonNode data) {
        String product = noticeField(data, "product");
        String code = noticeField(data, "code");
        String title = noticeField(data, "title");
        if (product.isBlank() || code.isBlank()) {
            throw new IllegalArgumentException("请输入机型和 TN 编码");
        }
        int changed;
        if (action.equals("delete")) {
            changed = jdbc.update("DELETE FROM epc.epc_tn WHERE product=? AND code=?", product, code);
        } else {
            byte[] pdf = decodePdf(data.path("content"));
            changed = action.equals("create")
                    ? jdbc.update("INSERT INTO epc.epc_tn VALUES (?,?,?,?) ON CONFLICT DO NOTHING", product, code, title, pdf)
                    : jdbc.update("UPDATE epc.epc_tn SET title=?,content=? WHERE product=? AND code=?", title, pdf, product, code);
        }
        if (changed == 0) {
            throw new IllegalArgumentException(action.equals("create") ? "该机型的 TN 编码已存在，请使用替换" : "TN 不存在，请刷新列表");
        }
        return Map.of("ok", true);
    }

    private static String noticeField(JsonNode body, String key) {
        var field = body.path(key);
        String value = field.asText("").strip();
        if (body.has(key) && (!field.isTextual() || value.codePointCount(0, value.length()) > 200 || value.indexOf(0) >= 0)) {
            throw new IllegalArgumentException("机型、编码和标题须为不超过 200 字符的文本");
        }
        return value;
    }

    private static byte[] decodePdf(JsonNode field) {
        int max = 10 * 1024 * 1024;
        if (!field.isTextual() || field.asText().length() > 4 * ((max + 2) / 3)) {
            throw new IllegalArgumentException("请选择不超过 10 MiB 的 PDF");
        }
        byte[] content;
        try {
            var encoded = field.asText();
            if (encoded.length() % 4 != 0) {
                throw new IllegalArgumentException();
            }
            content = java.util.Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("PDF 内容无效");
        }
        String text = new String(content, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (content.length > max || !text.startsWith("%PDF-") || !text.stripTrailing().endsWith("%%EOF")) {
            throw new IllegalArgumentException("请选择完整且不超过 10 MiB 的 PDF");
        }
        return content;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object desktopDirectory(String product) {
        var directories = jdbc.queryForList("SELECT revision,payload FROM epc.epc_directories WHERE product=?", product);
        var directory = directories.isEmpty() ? Map.<String, Object>of() : directories.getFirst();
        var nodes = tree((String) directory.getOrDefault("payload", "[]"));
        for (JsonNode node : nodes) {
            if (!node.has("parts")) {
                ((ObjectNode) node).putArray("parts");
            }
        }
        var mappings = jdbc.queryForList("SELECT revision FROM epc.epc_module_mappings WHERE product=?", Long.class, product);
        var catalogs = jdbc.queryForList("SELECT payload FROM epc.epc_product_catalog WHERE product=?", String.class, product);
        var sync = syncState();
        String signature = sync == null ? "" : (String) sync.get("source_signature");
        var token = json.createArrayNode().add(mappings.isEmpty() ? 0 : mappings.getFirst())
                .add(catalogs.isEmpty() ? 0 : tree(catalogs.getFirst()).path("revision").asLong()).add(signature);
        return Map.of("product", product, "content_revision", token.toString(),
                "revision", directory.getOrDefault("revision", 0), "nodes", nodes);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object desktopBom() {
        var rows = new ArrayList<>(jdbc.queryForList("SELECT * FROM epc.sbom_records ORDER BY id DESC"));
        var byProduct = new java.util.HashMap<String, Map<String, List<JsonNode>>>();
        for (var row : rows) {
            var assignment = byProduct.computeIfAbsent((String) row.get("product"), this::overrides);
            var lines = json.createArrayNode();
            for (JsonNode item : tree((String) row.get("lines"))) {
                assign(lines, normalizeLine(item), assignment.get(item.path("sku").asText()));
            }
            row.put("lines", lines);
            if (row.get("created_at") instanceof Timestamp stamp) {
                row.put("created_at", localTime(stamp));
            }
        }
        for (var catalog : jdbc.queryForList("SELECT product,product_name,payload FROM epc.epc_product_catalog ORDER BY product")) {
            String product = (String) catalog.get("product");
            var raw = tree((String) catalog.get("payload")).path("modules");
            var modules = raw.isArray() ? raw : json.createArrayNode();
            var current = rows.stream().filter(row -> product.equals(row.get("product"))
                    && ((Number) row.get("current")).longValue() == 1).toList();
            if (current.isEmpty()) {
                rows.add(new LinkedHashMap<>(Map.of("id", "epc-catalog:" + product, "product", product,
                        "product_name", catalog.get("product_name"), "current", 1, "version", "EPC目录",
                        "lines", List.of(), "catalog_only", true, "module_catalog", modules)));
            } else {
                current.forEach(row -> row.put("module_catalog", modules));
            }
        }
        return withSync("rows", rows);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object desktopRelations() {
        return withSync("relations", jdbc.queryForList(
                "SELECT payload FROM epc.replacement_relations ORDER BY position", String.class)
                .stream().map(this::tree).toList());
    }

    Map<String, Object> syncState() {
        var rows = jdbc.queryForList("""
                SELECT synced_at,source_signature,sbom_count,material_count FROM epc.epc_sync_state WHERE id=1
                """);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        if (row.get("synced_at") instanceof Timestamp stamp) {
            row.put("synced_at", localTime(stamp));
        }
        return row;
    }

    private Map<String, Object> withSync(String key, Object value) {
        var result = new LinkedHashMap<String, Object>();
        result.put(key, value);
        result.put("epc_sync", syncState());
        return result;
    }

    private ObjectNode normalizeLine(JsonNode line) {
        var normalized = json.createObjectNode();
        for (String field : List.of("sku", "description", "category", "module", "unit", "stopped_at", "stopped_ecn")) {
            normalized.set(field, line.has(field) ? line.get(field) : json.getNodeFactory().textNode(""));
        }
        String status = line.path("status").asText("");
        normalized.set("quantity", line.get("quantity"));
        normalized.put("attribute", line.path("attribute").asText(line.path("impact").asText("")));
        normalized.put("split", truthy(line.path("split")));
        normalized.put("serial", truthy(line.path("serial")));
        normalized.put("status", status.isEmpty() ? "在用" : status);
        if (line.has("row")) {
            normalized.set("row", line.get("row"));
        }
        return normalized;
    }

    private static boolean truthy(JsonNode item) {
        if (item.isNull() || item.isMissingNode()) {
            return false;
        }
        if (item.isNumber()) {
            return item.doubleValue() != 0;
        }
        if (item.isTextual()) {
            return !item.asText().isEmpty();
        }
        if (item.isContainerNode()) {
            return !item.isEmpty();
        }
        return item.asBoolean(false);
    }

    Object desktopGallery(String product, String module) {
        var images = new ArrayList<Map<String, Object>>();
        for (String key : jdbc.queryForList("""
                SELECT photo_key FROM epc.epc_photos WHERE kind='module' AND status='photo'
                """, String.class)) {
            JsonNode parts;
            try {
                parts = json.readTree(key);
            } catch (JsonProcessingException ignored) {
                continue;
            }
            if (parts == null || !parts.isArray() || parts.size() < 2 || parts.size() > 3
                    || !parts.get(0).asText().equals(product) || !parts.get(1).asText().equals(module)) {
                continue;
            }
            if (parts.size() == 2 || parts.get(2).isIntegralNumber() && parts.get(2).canConvertToInt()
                    && parts.get(2).asInt() >= 1) {
                images.add(Map.of("key", key, "number", parts.size() == 2 ? 1 : parts.get(2).asInt()));
            }
        }
        images.sort(java.util.Comparator.comparingInt(row -> (int) row.get("number")));
        return Map.of("images", images);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object desktopFaults(String product, String module, String sku, String code) {
        Set<String> aliases = new HashSet<>();
        if (!module.isEmpty() && !product.isEmpty()) {
            var assignment = overrides(product);
            for (String lines : jdbc.queryForList("""
                    SELECT lines FROM epc.sbom_records WHERE product=? AND current=1 ORDER BY id
                    """, String.class, product)) {
                for (JsonNode line : tree(lines)) {
                    var mapped = json.createArrayNode();
                    assign(mapped, (ObjectNode) line, assignment.get(line.path("sku").asText()));
                    for (var item : mapped) {
                        if (item.path("module").asText().equals(module)) {
                            aliases.addAll(parts(item.path("original_module").asText(), "[;；]"));
                        }
                    }
                }
            }
        }
        var rows = new ArrayList<Map<String, String>>();
        for (var item : faultRows(product)) {
            if (!matchesCode(item, code)) {
                continue;
            }
            var modules = parts((String) item.get("module"), "[，,;；、]");
            var materials = tree((String) item.get("materials"));
            if (!module.isEmpty() && !modules.isEmpty() && !modules.contains(module)
                    && java.util.Collections.disjoint(modules, aliases)
                    || !sku.isEmpty() && !materials.isEmpty() && !RoleSessions.has(materials, sku)) {
                continue;
            }
            var row = new LinkedHashMap<String, String>();
            for (String field : List.of("codes", "cause", "checks")) {
                row.put(field, ((String) item.get(field)).strip());
            }
            if (row.values().stream().anyMatch(value -> !value.isEmpty())) {
                rows.add(row);
            }
        }
        return Map.of("rows", rows);
    }

    Object desktopFaultMaterials(String product, String code) {
        if (product.isEmpty() || code.isEmpty()) {
            throw new IllegalArgumentException("请输入机型信息和故障代码");
        }
        var materials = new LinkedHashSet<String>();
        int matches = 0;
        for (var item : faultRows(product)) {
            if (matchesCode(item, code)) {
                matches++;
                tree((String) item.get("materials")).forEach(sku -> materials.add(sku.asText()));
            }
        }
        return Map.of("materials", materials, "matched_records", matches);
    }

    private List<Map<String, Object>> faultRows(String product) {
        return jdbc.queryForList("""
                SELECT product,module,codes,cause,checks,materials FROM epc.epc_faults
                ORDER BY updated_at DESC,id DESC
                """).stream().filter(row -> ((String) row.get("product")).strip().isEmpty()
                || ((String) row.get("product")).strip().equalsIgnoreCase(product)).toList();
    }

    private static boolean matchesCode(Map<String, Object> row, String code) {
        return code.isEmpty() || parts((String) row.get("codes"), "[,，;；、\n]+")
                .stream().anyMatch(part -> part.equalsIgnoreCase(code));
    }

    private static List<String> parts(String text, String separator) {
        return Arrays.stream(text.split(separator)).map(String::strip).filter(value -> !value.isEmpty()).toList();
    }

    String updated() {
        var rows = jdbc.query("SELECT synced_at FROM epc.epc_sync_state WHERE id=1", (row, n) -> row.getTimestamp(1));
        return rows.isEmpty() || rows.getFirst() == null ? "" : localTime(rows.getFirst());
    }

    private static String localTime(Timestamp timestamp) {
        return timestamp.toInstant().atZone(ZoneId.of("Asia/Shanghai")).toLocalDateTime()
                .format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }

    private JsonNode firstArray(String sql, String parameter) {
        var rows = jdbc.queryForList(sql, String.class, parameter);
        return rows.isEmpty() ? json.createArrayNode() : tree(rows.getFirst());
    }

    private JsonNode tree(String source) {
        try {
            return json.readTree(source);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("EPC 数据格式无效", failure);
        }
    }

    private static boolean active(JsonNode line) {
        String status = line.path("status").asText("");
        return !status.equals("停用") && !status.equals("已移出");
    }
}
