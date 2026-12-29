-- One resume per user, as plain text.
CREATE TABLE resumes (
  user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  content text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- Kept out of applications, so listing them doesn't load every job description.
CREATE TABLE job_fits (
  application_id uuid PRIMARY KEY REFERENCES applications(id) ON DELETE CASCADE,
  job_description text NOT NULL,
  -- The last check of the resume against this description, if there was one.
  result jsonb,
  -- Which version of the resume it checked, to tell when the result is out of date.
  resume_updated_at timestamptz
);

-- Keeps them out of Supabase's public REST API, like every other table (see V6).
ALTER TABLE resumes ENABLE ROW LEVEL SECURITY;
ALTER TABLE job_fits ENABLE ROW LEVEL SECURITY;
