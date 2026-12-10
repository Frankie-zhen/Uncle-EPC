package com.parts.planning;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
class NetworkDatabase {
    private static final List<String> BASELINE = List.of("001_tables", "002_indexes", "005_constraints");
    private static final String EPC_BASELINE = "001_epc_baseline";
    private static final String NETWORK_BASELINE = "001_network_baseline";
    static final String ROCKY_BASELINE = "001_rocky_baseline";
    private static final String LEDGER = "public.planning_java_migrations";

    @Bean
    SmartInitializingSingleton databaseStartup(DataSource dataSource, JdbcTemplate jdbc,
            @Value("${planning.migrate}") boolean migrate,
            @Value("${planning.restore-rocky}") boolean rockyRestore) {
        return () -> {
            try (var connection = dataSource.getConnection()) {
                var name = scalar(connection, "SELECT current_database()");
                if (!name.matches("(?:epc_java|planning_java)(?:_[a-z0-9_]+)?")) {
                    throw new IllegalStateException("EPC 需要独立的 epc_java 或 planning_java PostgreSQL 数据库");
                }
                if (migrate) {
                    migrate(connection, rockyRestore);
                }
            } catch (Exception error) {
                throw new IllegalStateException("EPC 数据库初始化失败", error);
            }
            if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM " + LEDGER
                    + " WHERE version = '002_epc_h5') AND EXISTS(SELECT 1 FROM " + LEDGER
                    + " WHERE version = '003_personnel_audit')", Boolean.class))) {
                throw new IllegalStateException("请先初始化 EPC 数据库");
            }
        };
    }

    private static void migrate(Connection connection, boolean rockyRestore) throws Exception {
        connection.setAutoCommit(false);
        try (var sql = connection.createStatement()) {
            sql.execute("SELECT pg_advisory_xact_lock(1834736814, 901)");
            sql.execute("CREATE TABLE IF NOT EXISTS " + LEDGER
                    + " (version text PRIMARY KEY, installed_at timestamptz NOT NULL DEFAULT now())");
            boolean standardInstalled = installed(connection, EPC_BASELINE) || installed(connection, NETWORK_BASELINE);
            if (rockyRestore && standardInstalled) {
                throw new IllegalStateException("该数据库已登记为标准基线，请使用单独的 Rocky 备份恢复库");
            }
            if (!standardInstalled && !installed(connection, ROCKY_BASELINE)) {
                boolean partial;
                try (var rows = sql.executeQuery("""
                        SELECT EXISTS(SELECT 1 FROM information_schema.schemata
                          WHERE schema_name IN ('epc', 'masterdata'))
                        """)) {
                    rows.next();
                    partial = rows.getBoolean(1);
                }
                if (rockyRestore) {
                    verifyRockyRestore(connection);
                    sql.execute(read("db/rocky/001_restore_support.sql"));
                    verifyRockyEpc(connection);
                } else if (partial) {
                    verifyRestoredBaseline(connection);
                } else {
                    for (String script : BASELINE) {
                        sql.execute(read("db/epc/" + script + ".sql"));
                    }
                }
                try (var record = connection.prepareStatement("INSERT INTO " + LEDGER + " (version) VALUES (?)")) {
                    record.setString(1, rockyRestore ? ROCKY_BASELINE : EPC_BASELINE);
                    record.executeUpdate();
                }
            }
            if (!installed(connection, "002_epc_h5")) {
                sql.execute(read("db/epc/002_epc_h5.sql"));
                sql.execute("INSERT INTO " + LEDGER + " (version) VALUES ('002_epc_h5')");
            }
            if (!installed(connection, "003_personnel_audit")) {
                sql.execute(read("db/epc/003_personnel_audit.sql"));
                sql.execute("INSERT INTO " + LEDGER + " (version) VALUES ('003_personnel_audit')");
            }
            connection.commit();
        } catch (Exception failure) {
            connection.rollback();
            throw failure;
        }
    }

    static boolean rocky(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM " + LEDGER + " WHERE version=?)", Boolean.class, ROCKY_BASELINE));
    }

    private static boolean relationExists(Connection connection, String name) throws SQLException {
        try (var query = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            query.setString(1, name);
            try (var result = query.executeQuery()) {
                result.next();
                return result.getBoolean(1);
            }
        }
    }

    private static void verifyRockyRestore(Connection connection) throws SQLException {
        for (String relation : List.of(
                "masterdata.material_master", "masterdata.replacement_relations",
                "masterdata.sbom_records", "masterdata.sbom_new_material_imports",
                "epc.epc_directories", "epc.epc_faults", "epc.epc_photos",
                "epc.epc_sync_state", "epc.sbom_records", "epc.material_master",
                "epc.replacement_relations", "epc.sbom_new_material_imports")) {
            if (!relationExists(connection, relation)) {
                throw new IllegalStateException("Rocky 备份缺少 " + relation);
            }
        }
    }

    private static void verifyRockyEpc(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("SELECT code,title,stored_name,original_name,updated_at FROM epc.epc_tn LIMIT 0");
            statement.execute("SELECT code,sku FROM epc.epc_tn_materials LIMIT 0");
            statement.execute("SELECT code,target_kind,target_id FROM epc.epc_tn_links LIMIT 0");
            statement.execute("SELECT product,product_name,payload FROM epc.epc_product_catalog LIMIT 0");
            statement.execute("SELECT product,revision,payload FROM epc.epc_module_mappings LIMIT 0");
        }
    }

    private static void verifyRestoredBaseline(Connection connection) throws Exception {
        var tables = java.util.regex.Pattern.compile("(?m)^CREATE TABLE (\\w+)\\.\"(\\w+)\" \\(")
                .matcher(read("db/epc/001_tables.sql"));
        try (var statement = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            while (tables.find()) {
                String name = tables.group(1) + "." + tables.group(2);
                statement.setString(1, tables.group(1) + "." + '"' + tables.group(2) + '"');
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    if (!rows.getBoolean(1)) {
                        throw new IllegalStateException("恢复的数据库缺少 " + name);
                    }
                }
            }
        }
    }

    private static boolean installed(Connection connection, String version) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM " + LEDGER + " WHERE version = ?")) {
            statement.setString(1, version);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static String scalar(Connection connection, String query) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(query)) {
            rows.next();
            return rows.getString(1);
        }
    }

    private static String read(String path) throws java.io.IOException {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
