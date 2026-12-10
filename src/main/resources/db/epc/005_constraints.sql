-- EPC & Masterdata constraints
ALTER TABLE epc."epc_photos" ADD CHECK (kind IN ('model','module','part')) NOT VALID;
ALTER TABLE epc."epc_photos" ADD CHECK (status IN ('photo','none')) NOT VALID;
ALTER TABLE epc."epc_photos" ADD CHECK ((status='photo' AND mime IS NOT NULL AND content IS NOT NULL)
               OR (status='none' AND mime IS NULL AND content IS NULL)) NOT VALID;
ALTER TABLE epc."epc_sync_state" ADD CHECK (id=1) NOT VALID;
