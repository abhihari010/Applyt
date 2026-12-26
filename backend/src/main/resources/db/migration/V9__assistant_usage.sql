-- How many messages each user has sent the assistant in each month.
CREATE TABLE assistant_usage (
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  -- The first day of the month, in UTC.
  month date NOT NULL,
  messages integer NOT NULL,
  PRIMARY KEY (user_id, month),
  CHECK (EXTRACT(DAY FROM month) = 1)
);

-- Keeps it out of Supabase's public REST API, like every other table (see V6).
ALTER TABLE assistant_usage ENABLE ROW LEVEL SECURITY;
