-- The last interview prep written from this description, and the version of the resume it used.
ALTER TABLE job_fits
  ADD COLUMN prep jsonb,
  ADD COLUMN prep_resume_updated_at timestamptz;
