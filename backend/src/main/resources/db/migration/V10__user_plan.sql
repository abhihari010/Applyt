-- Which plan each user is on. It sets their monthly limit of assistant messages.
-- Not mapped in the User entity, so saving a user can't change it.
ALTER TABLE users ADD COLUMN plan text NOT NULL DEFAULT 'FREE' CHECK (plan IN ('FREE', 'PRO'));
