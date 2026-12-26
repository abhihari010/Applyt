-- Each plan has its own count, so changing plan mid-month starts on that plan's own allowance.
-- messages now counts only the ones sent on the free plan.
ALTER TABLE assistant_usage ADD COLUMN pro_messages integer NOT NULL DEFAULT 0;
