-- Store only a SHA-256 hash of verification tokens, like password reset tokens.
-- Tokens last 15 minutes and old plaintext ones can't be hashed into links already sent,
-- so they are dropped; affected users get a new link the next time they log in.
DELETE FROM email_verification_tokens;
DROP INDEX IF EXISTS idx_email_verification_tokens_token;
ALTER TABLE email_verification_tokens RENAME COLUMN token TO token_hash;
