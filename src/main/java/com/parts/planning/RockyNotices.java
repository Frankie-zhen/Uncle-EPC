package com.parts.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
class RockyNotices {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final Set<String> KINDS = Set.of("model", "module", "directory", "part");
    private static final int MAX_PDF = 20 * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Path directory;

    RockyNotices(JdbcTemplate jdbc, ObjectMapper json, @Value("${planning.rocky-tn-dir}") String directory) {
        this.jdbc = jdbc;
        this.json = json;
        this.directory = directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
    }

    boolean active() {
        return NetworkDatabase.rocky(jdbc);
    }

    Object notices(String kind, String target, String product, String sku, boolean desktop) throws JsonProcessingException {
        if (kind.isEmpty() && !sku.isEmpty()) {
            kind = "part";
        } else if (kind.isEmpty() && target.isEmpty() && !product.isEmpty() && !desktop) {
            kind = "model";
            target = product;
        } else if (kind.isEmpty() && desktop) {
            kind = "part";
        }
        if (kind.equals("part") && target.isEmpty()) {
            target = sku;
        }
        if (!KINDS.contains(kind) || target.isEmpty()) {
            throw new IllegalArgumentException("请选择整机、模块、组件或物料编码");
        }

        List<Map<String, Object>> rows;
        if (kind.equals("part")) {
            requirePhysical(product);
            String pair = product.isEmpty() ? "" : json.writeValueAsString(List.of(product, target));
            rows = jdbc.queryForList("""
                    SELECT t.code,t.title FROM epc.epc_tn t
                    WHERE EXISTS (SELECT 1 FROM epc.epc_tn_materials m
                                  WHERE m.code=t.code AND lower(m.sku)=lower(?))
                       OR EXISTS (SELECT 1 FROM epc.epc_tn_links l
                                  WHERE l.code=t.code AND l.target_kind='part' AND l.target_id=?)
                    ORDER BY t.updated_at DESC,t.code
                    """, target, pair);
        } else {
            if (kind.equals("model")) {
                requirePhysical(target);
            } else {
                var pair = json.readTree(target);
                if (pair == null || !pair.isArray() || pair.size() != 2
                        || !pair.get(0).isTextual() || pair.get(0).asText().isBlank()
                        || !pair.get(1).isTextual() || pair.get(1).asText().isBlank()) {
                    throw new IllegalArgumentException("关联对象无效");
                }
                requirePhysical(pair.get(0).asText());
            }
            rows = jdbc.queryForList("""
                    SELECT t.code,t.title FROM epc.epc_tn t JOIN epc.epc_tn_links l ON l.code=t.code
                    WHERE l.target_kind=? AND l.target_id=? ORDER BY t.updated_at DESC,t.code
                    """, kind, target);
        }

        if (desktop && kind.equals("part")) {
            return Map.of("kind", kind, "id", target, "sku", target, "rows", rows);
        }
        return Map.of("kind", kind, "id", target, "rows", rows);
    }

    byte[] pdf(String code) {
        if (code.isEmpty()) {
            throw new IllegalArgumentException("请指定 TN 编码");
        }
        var names = jdbc.queryForList("""
                SELECT stored_name FROM epc.epc_tn WHERE lower(code)=lower(?)
                ORDER BY (code=?) DESC,code LIMIT 1
                """, String.class, code, code);
        if (names.isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND, "TN 记录不存在");
        }
        Path path = attachment(names.getFirst());
        if (path == null) {
            throw new ResponseStatusException(NOT_FOUND, "PDF 原文不存在");
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new ResponseStatusException(NOT_FOUND, "PDF 原文不存在");
        }
        try (var stream = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] content = stream.readNBytes(MAX_PDF + 1);
            if (content.length == 0 || content.length > MAX_PDF) {
                throw new ResponseStatusException(NOT_FOUND, "PDF 原文大小无效");
            }
            return content;
        } catch (IOException failure) {
            throw new ResponseStatusException(NOT_FOUND, "PDF 原文不可读取");
        }
    }

    @Transactional(rollbackFor = IOException.class)
    public Object maintainExisting(String action, JsonNode data) throws IOException {
        String code = data.path("code").asText("").strip();
        if (code.isEmpty()) {
            throw new IllegalArgumentException("请指定 TN 编码");
        }
        var rows = jdbc.queryForList("""
                SELECT code,stored_name FROM epc.epc_tn WHERE lower(code)=lower(?)
                ORDER BY (code=?) DESC,code LIMIT 1 FOR UPDATE
                """, code, code);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("TN 记录已不存在，请刷新后重试");
        }
        var row = rows.getFirst();
        String existingCode = (String) row.get("code");
        String previousFile = (String) row.get("stored_name");
        if (action.equals("delete")) {
            jdbc.update("DELETE FROM epc.epc_tn_materials WHERE code=?", existingCode);
            jdbc.update("DELETE FROM epc.epc_tn_links WHERE code=?", existingCode);
            jdbc.update("DELETE FROM epc.epc_tn WHERE code=?", existingCode);
        } else {
            var raw = data.path("content");
            if (!raw.isTextual() || raw.asText().isEmpty() || raw.asText().length() > 4 * ((MAX_PDF + 2) / 3)) {
                throw new IllegalArgumentException("请上传不超过 20MB 的 PDF 原文");
            }
            byte[] content = Base64.getDecoder().decode(raw.asText());
            String filename = data.path("filename").asText("document.pdf").strip();
            if (filename.isEmpty()) {
                filename = "document.pdf";
            }
            if (content.length > MAX_PDF || content.length < 4 || content[0] != '%'
                    || content[1] != 'P' || content[2] != 'D' || content[3] != 'F'
                    || !isPdfName(filename)) {
                throw new IllegalArgumentException("仅支持不超过 20MB 的 PDF 文件");
            }
            if (directory == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("请配置 Java 备用库的 TN PDF 副本目录");
            }
            Path newFile = Files.createFile(directory.resolve(UUID.randomUUID().toString().replace("-", "") + ".pdf"));
            cleanupAttachment(newFile, false);
            Files.write(newFile, content, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            jdbc.update("""
                    UPDATE epc.epc_tn
                    SET stored_name=?,original_name=?,updated_at=?,ingest_hash='',ingest_resolved='[]',ingest_warnings='[]'
                    WHERE code=?
                    """, newFile.getFileName().toString(), filename,
                    LocalDateTime.now(SHANGHAI).truncatedTo(ChronoUnit.SECONDS).format(
                            java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")), existingCode);
        }
        Path previous = attachment(previousFile);
        if (previous != null && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM epc.epc_tn WHERE stored_name=?)", Boolean.class, previousFile))) {
            cleanupAttachment(previous, true);
        }
        return action.equals("delete") ? Map.of("deleted", true, "code", existingCode)
                : Map.of("code", existingCode, "updated", true, "created", false);
    }

    private static void cleanupAttachment(Path path, boolean onCommit) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if ((onCommit && status == STATUS_COMMITTED) || (!onCommit && status == STATUS_ROLLED_BACK)) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException failure) {
                        LoggerFactory.getLogger(RockyNotices.class).warn("TN PDF 副本待清理");
                    }
                }
            }
        });
    }

    private Path attachment(String filename) {
        return directory != null && Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && isPdfName(filename)
                ? directory.resolve(filename) : null;
    }

    private static boolean isPdfName(String filename) {
        return filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".pdf")
                && filename.indexOf('/') < 0 && filename.indexOf('\\') < 0
                && filename.chars().noneMatch(Character::isISOControl);
    }

    private static void requirePhysical(String product) {
        if (product.strip().equalsIgnoreCase("LABAS MAX/MIX")) {
            throw new IllegalArgumentException("该机型仅用于后台装机统计，不提供机型信息查询或维护");
        }
    }
}
