-- Retention may delete old rows, but nothing may rewrite history.
CREATE FUNCTION refuse_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% rows cannot be changed', TG_TABLE_NAME;
END;
$$;

CREATE TRIGGER audit_events_immutable BEFORE UPDATE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION refuse_update();

CREATE TRIGGER settings_revisions_immutable BEFORE UPDATE ON settings_revisions
    FOR EACH ROW EXECUTE FUNCTION refuse_update();
