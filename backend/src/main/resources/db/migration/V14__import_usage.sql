-- How many imports each user has had Gemini read today, because each one costs money.
CREATE TABLE import_usage (
  user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  -- In UTC. The count starts again when this changes.
  day date NOT NULL,
  imports integer NOT NULL
);

-- Keeps it out of Supabase's public REST API, like every other table (see V6).
ALTER TABLE import_usage ENABLE ROW LEVEL SECURITY;
