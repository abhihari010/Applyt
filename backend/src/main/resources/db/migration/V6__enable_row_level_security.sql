-- Supabase exposes every table in the public schema through its REST API using the public anon key.
-- Enabling RLS with no policies denies that API all access. The backend connects as the table owner,
-- which RLS doesn't apply to (no FORCE), so the app keeps working.
DO $$
DECLARE
  t record;
BEGIN
  -- flyway_schema_history is locked while migrations run, so afterMigrate.sql handles it.
  FOR t IN SELECT tablename, tableowner FROM pg_tables
           WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history' LOOP
    -- Stop rather than lock the app out of a table it can't bypass RLS on.
    IF t.tableowner <> current_user
       AND NOT (SELECT rolbypassrls OR rolsuper FROM pg_roles WHERE rolname = current_user) THEN
      RAISE EXCEPTION 'Table % is owned by %, not %; enabling RLS would block the app', t.tablename, t.tableowner, current_user;
    END IF;
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', t.tablename);
  END LOOP;
END $$;
