-- Files in storage that no attachment points to. An upload is listed here until it's confirmed, and a file is
-- listed when its application is deleted. No foreign key: a row has to outlive the application it came from.
CREATE TABLE files_to_delete (
  object_key text PRIMARY KEY,
  delete_after timestamptz NOT NULL
);

ALTER TABLE files_to_delete ENABLE ROW LEVEL SECURITY;
