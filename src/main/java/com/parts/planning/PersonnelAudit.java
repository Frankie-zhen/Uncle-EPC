package com.parts.planning;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("!h5 & !h5-owner")
class PersonnelAudit {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private final JdbcTemplate jdbc;
    private final RoleSessions roles;

    PersonnelAudit(JdbcTemplate jdbc, RoleSessions roles) {
        this.jdbc = jdbc;
        this.roles = roles;
    }

    void operation(RoleSessions.Access actor, HttpServletRequest request, String module, String action) {
        try {
            var account = roles.config().path("users").path(actor.username());
            jdbc.update("""
                    INSERT INTO personnel_audit.operation_log
                    (account,employee_no,source_ip,module_name,action_name,outcome,summary)
                    VALUES (?,?,?,?,?,'success',?)
                    """, actor.username(), account.path("identity").asText(""), roles.client(request), module, action,
                    actor.preview() ? "角色预览中，预览组=" + actor.group() : "");
        } catch (java.io.IOException | org.springframework.dao.DataAccessException error) {
            org.slf4j.LoggerFactory.getLogger(PersonnelAudit.class).warn("人员操作日志写入失败");
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> query(boolean login, Map<String, String> input) {
        String table = login ? "personnel_audit.login_log" : "personnel_audit.operation_log";
        var labels = login ? Map.of("success", "成功", "failure", "失败", "logout", "退出")
                : Map.of("success", "成功", "failure", "失败", "accepted", "已受理");
        int page = positive(input.get("page"), 1, 100_000, "页码不正确");
        int size = positive(input.get("page_size"), 20, 100, "每页条数须为 1–100");
        List<String> clauses = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        String text = input.getOrDefault("q", "").toLowerCase(Locale.ROOT);
        if (text.length() > 40) {
            throw new IllegalArgumentException("检索词最多 40 个字符");
        }
        if (!text.isEmpty()) {
            var columns = new ArrayList<>(List.of("account", "employee_no", "summary"));
            if (!login) {
                columns.addAll(List.of("module_name", "action_name"));
            }
            clauses.add("(" + String.join(" OR ", columns.stream().map(column -> "strpos(lower(" + column + "),?)>0").toList()) + ")");
            columns.forEach(column -> values.add(text));
        }
        String outcome = input.getOrDefault("outcome", "");
        if (!outcome.isEmpty()) {
            String code = labels.containsKey(outcome) ? outcome : labels.entrySet().stream()
                    .filter(item -> item.getValue().equals(outcome)).map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("结果筛选项不正确"));
            clauses.add("outcome=?");
            values.add(code);
        }
        var start = time(input.get("from"), false);
        var end = time(input.get("to"), true);
        if (start != null && end != null && start.isAfter(end)) {
            throw new IllegalArgumentException("开始时间不能晚于结束时间");
        }
        if (start != null) {
            clauses.add("occurred_at>=?");
            values.add(start);
        }
        if (end != null) {
            clauses.add("occurred_at<=?");
            values.add(end);
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        Long total = jdbc.queryForObject("SELECT count(*) FROM " + table + where, Long.class, values.toArray());
        values.addAll(Arrays.asList(size, (page - 1) * size));
        var rows = jdbc.queryForList("SELECT id,account,employee_no,source_ip,outcome,summary,"
                + "to_char(occurred_at AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI:SS') AS occurred_at"
                + (login ? "" : ",module_name,action_name") + " FROM " + table + where
                + " ORDER BY " + table + ".occurred_at DESC,id DESC LIMIT ? OFFSET ?", values.toArray());
        rows.forEach(row -> {
            row.put("outcome_label", labels.get(row.get("outcome")));
            row.put("timezone", SHANGHAI.getId());
        });
        return Map.of("page", page, "page_size", size, "total", total, "rows", rows, "timezone", SHANGHAI.getId());
    }

    private static int positive(String value, int fallback, int maximum, String message) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            if (value.matches("[0-9]+")) {
                int number = Integer.parseInt(value);
                if (number >= 1 && number <= maximum) {
                    return number;
                }
            }
        } catch (NumberFormatException ignored) {
            // Oversized page numbers use the same validation response.
        }
        throw new IllegalArgumentException(message);
    }

    private static java.time.OffsetDateTime time(String value, boolean end) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String text = value.strip();
        try {
            LocalDateTime parsed = text.length() == 10
                    ? LocalDate.parse(text).atTime(end ? LocalTime.of(23, 59, 59) : LocalTime.MIDNIGHT)
                    : LocalDateTime.parse(text, DATE_TIME);
            return parsed.atZone(SHANGHAI).toOffsetDateTime();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("时间格式应为 YYYY-MM-DD 或 YYYY-MM-DD HH:MM:SS");
        }
    }
}
