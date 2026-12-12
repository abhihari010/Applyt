-- Runs after every migrate, once Flyway has released its schema history table (see V6).
ALTER TABLE public.flyway_schema_history ENABLE ROW LEVEL SECURITY;
