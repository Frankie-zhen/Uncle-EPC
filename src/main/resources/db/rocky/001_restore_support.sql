-- Auxiliary EPC tables queried by Java. Keep any tables and rows already in the backup.
CREATE TABLE IF NOT EXISTS epc.epc_module_mappings (
    product text PRIMARY KEY,
    revision bigint NOT NULL,
    payload text NOT NULL,
    updated_at text NOT NULL
);
CREATE TABLE IF NOT EXISTS epc.epc_product_catalog (
    product text PRIMARY KEY,
    product_name text NOT NULL,
    payload text NOT NULL
);

-- Rocky stores TN metadata separately from PDF files.
CREATE TABLE IF NOT EXISTS epc.epc_tn (
    code text PRIMARY KEY,
    title text NOT NULL DEFAULT '',
    stored_name text NOT NULL,
    original_name text NOT NULL DEFAULT '',
    updated_at text NOT NULL
);
ALTER TABLE epc.epc_tn ADD COLUMN IF NOT EXISTS ingest_hash text NOT NULL DEFAULT '';
ALTER TABLE epc.epc_tn ADD COLUMN IF NOT EXISTS ingest_resolved text NOT NULL DEFAULT '[]';
ALTER TABLE epc.epc_tn ADD COLUMN IF NOT EXISTS ingest_warnings text NOT NULL DEFAULT '[]';
CREATE TABLE IF NOT EXISTS epc.epc_tn_materials (
    code text NOT NULL,
    sku text NOT NULL,
    PRIMARY KEY (code, sku)
);
CREATE TABLE IF NOT EXISTS epc.epc_tn_links (
    code text NOT NULL,
    target_kind text NOT NULL,
    target_id text NOT NULL,
    PRIMARY KEY (code, target_kind, target_id)
);
