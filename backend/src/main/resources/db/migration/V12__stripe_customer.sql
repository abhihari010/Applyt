-- Links a user to their Stripe customer. Set the first time they start a checkout.
ALTER TABLE users ADD COLUMN stripe_customer_id text UNIQUE;
