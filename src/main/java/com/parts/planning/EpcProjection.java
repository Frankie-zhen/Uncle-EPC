package com.parts.planning;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class EpcProjection {
    private static final String MATERIALS = """
            SELECT sku, jsonb_strip_nulls(jsonb_build_object(
              '物料名称', payload::jsonb->'物料名称', '物料描述', payload::jsonb->'物料描述',
              '物料品类', payload::jsonb->'物料品类', '物料类别', payload::jsonb->'物料类别',
              '生命周期', payload::jsonb->'生命周期', '规格', payload::jsonb->'规格',
              '是否区分序列号', payload::jsonb->'是否区分序列号'))::text AS payload
            FROM masterdata.material_master
            """;
    private final JdbcTemplate jdbc;

    EpcProjection(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public boolean sync() {
        // Non-blocking transaction lock avoids using a snapshot taken before another sync committed.
        Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(1834736814, 902)", Boolean.class);
        if (!Boolean.TRUE.equals(locked)) {
            return false;
        }
        String signature = jdbc.queryForObject("""
                SELECT 'java:' || md5(concat(
                    (SELECT jsonb_agg(to_jsonb(b) ORDER BY id) FROM masterdata.sbom_records b WHERE current=1),
                    (SELECT jsonb_agg(to_jsonb(m) ORDER BY sku) FROM (%s) m),
                    (SELECT jsonb_agg(payload::jsonb ORDER BY position) FROM masterdata.replacement_relations),
                    (SELECT jsonb_agg(to_jsonb(i) ORDER BY created_at, id) FROM masterdata.sbom_new_material_imports i)))
                """.formatted(MATERIALS), String.class);
        List<String> old = jdbc.queryForList("SELECT source_signature FROM epc.epc_sync_state WHERE id=1", String.class);
        if (!old.isEmpty() && old.getFirst().equals(signature)) {
            return false;
        }
        jdbc.update("DELETE FROM epc.sbom_records");
        jdbc.update("DELETE FROM epc.material_master");
        jdbc.update("DELETE FROM epc.replacement_relations");
        jdbc.update("DELETE FROM epc.sbom_new_material_imports");
        int boms = jdbc.update("""
                INSERT INTO epc.sbom_records (id,product,product_name,version,variant,batch,ecn,lines,created_at,current)
                SELECT id,product,product_name,version,variant,batch,ecn,lines,created_at,1
                FROM masterdata.sbom_records WHERE current=1
                """);
        int materials = jdbc.update("INSERT INTO epc.material_master (sku,payload) " + MATERIALS);
        jdbc.update("""
                INSERT INTO epc.replacement_relations (position,payload)
                SELECT row_number() OVER (ORDER BY position)-1,payload FROM masterdata.replacement_relations
                """);
        jdbc.update("""
                INSERT INTO epc.sbom_new_material_imports (position,result,created_at)
                SELECT row_number() OVER (ORDER BY created_at, id)-1,result,created_at::text
                FROM masterdata.sbom_new_material_imports
                """);
        jdbc.update("""
                INSERT INTO epc.epc_sync_state (id,synced_at,source_signature,sbom_count,material_count)
                VALUES (1,date_trunc('second',now()),?,?,?) ON CONFLICT (id) DO UPDATE SET
                  synced_at=excluded.synced_at, source_signature=excluded.source_signature,
                  sbom_count=excluded.sbom_count, material_count=excluded.material_count
                """, signature, boms, materials);
        return true;
    }
}
