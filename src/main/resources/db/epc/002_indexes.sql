-- EPC & Masterdata indexes
CREATE INDEX IF NOT EXISTS "sbom_records_product" ON masterdata."sbom_records" (product,current);
