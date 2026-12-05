CREATE TABLE IF NOT EXISTS pro_licenses (
  purchase_token_hash TEXT PRIMARY KEY,
  product_id TEXT NOT NULL,
  order_id TEXT,
  device_id TEXT NOT NULL,
  transfer_used INTEGER NOT NULL DEFAULT 0 CHECK (transfer_used IN (0, 1)),
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'revoked')),
  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  updated_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
);

CREATE INDEX IF NOT EXISTS idx_pro_licenses_device_id ON pro_licenses(device_id);
