-- Changes the assistant proposed and the user hasn't confirmed or dismissed yet.
CREATE TABLE pending_actions (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  application_id uuid NOT NULL REFERENCES applications(id) ON DELETE CASCADE,
  type text NOT NULL,
  summary text NOT NULL,
  status text,
  content text,
  remind_at timestamptz,
  expires_at timestamptz NOT NULL
);

CREATE INDEX idx_pending_actions_user_id ON pending_actions(user_id);
CREATE INDEX idx_pending_actions_application_id ON pending_actions(application_id);

-- Keeps it out of Supabase's public REST API, like every other table (see V6).
ALTER TABLE pending_actions ENABLE ROW LEVEL SECURITY;
