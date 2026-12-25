-- Retention may delete old rows, but nothing may rewrite history.
CREATE TRIGGER audit_events_immutable BEFORE UPDATE ON audit_events
BEGIN SELECT RAISE(ABORT, 'audit_events rows cannot be changed'); END;

CREATE TRIGGER settings_revisions_immutable BEFORE UPDATE ON settings_revisions
BEGIN SELECT RAISE(ABORT, 'settings_revisions rows cannot be changed'); END;
