CREATE TABLE IF NOT EXISTS epc.epc_tn (
    product text NOT NULL,
    code text NOT NULL,
    title text NOT NULL DEFAULT '',
    content bytea NOT NULL,
    PRIMARY KEY (product, code)
);
CREATE SCHEMA IF NOT EXISTS standard_epc_h5_access;
SET LOCAL search_path TO standard_epc_h5_access, public;
CREATE TABLE IF NOT EXISTS settings (key text PRIMARY KEY, value text NOT NULL);
INSERT INTO settings VALUES ('enabled', '1') ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS visitors (
    id text PRIMARY KEY, first_seen double precision NOT NULL, last_seen double precision NOT NULL,
    visits integer NOT NULL, last_ip text NOT NULL, client text NOT NULL, last_product text NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS invitation_codes (
    id text PRIMARY KEY, label text NOT NULL, digest text UNIQUE NOT NULL,
    expires double precision NOT NULL, revoked integer NOT NULL DEFAULT 0,
    created double precision NOT NULL, max_ips integer NOT NULL DEFAULT 5 CHECK (max_ips >= 1),
    products text NOT NULL DEFAULT '[]'
);
ALTER TABLE invitation_codes ADD COLUMN IF NOT EXISTS products text NOT NULL DEFAULT '[]';
CREATE TABLE IF NOT EXISTS invitation_ips (
    invite_id text NOT NULL REFERENCES invitation_codes(id), ip text NOT NULL,
    first_seen double precision NOT NULL, last_seen double precision NOT NULL, PRIMARY KEY (invite_id, ip)
);
CREATE TABLE IF NOT EXISTS access_sessions (
    digest text PRIMARY KEY, invite_id text NOT NULL, ip text NOT NULL, employee text NOT NULL,
    expires double precision NOT NULL, FOREIGN KEY (invite_id, ip) REFERENCES invitation_ips(invite_id, ip)
);
CREATE TABLE IF NOT EXISTS access_visits (
    invite_id text NOT NULL, employee text NOT NULL, ip text NOT NULL,
    first_seen double precision NOT NULL, last_seen double precision NOT NULL, visits integer NOT NULL,
    client text NOT NULL, last_product text NOT NULL DEFAULT '', PRIMARY KEY (invite_id, employee, ip),
    FOREIGN KEY (invite_id, ip) REFERENCES invitation_ips(invite_id, ip)
);
