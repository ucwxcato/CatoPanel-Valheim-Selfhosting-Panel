-- For the panel-wide activity page and for deleting old rows. V1 has one for a single server.
CREATE INDEX ix_audit_events_at ON audit_events (at);
