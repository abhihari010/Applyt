package com.apptracker.billing;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.apptracker.agent.AssistantUsage;
import com.apptracker.exception.BadRequestException;

/**
 * Stripe decides who is on Pro. users.plan is a copy, refreshed whenever Stripe says something changed.
 * Only sync has a transaction. In the others it would hold a database connection while Stripe answers.
 */
@Service
public class BillingService {

    private final JdbcClient jdbc;
    private final StripeGateway stripe;
    private final AssistantUsage usage;
    private final String settingsUrl;

    /** canUpgrade and canManage say which button to show. */
    public record Billing(String plan, int freeLimit, int proLimit, boolean canUpgrade, boolean canManage) {
    }

    private record Account(UUID id, String email, String plan, String stripeCustomerId) {
    }

    public BillingService(JdbcClient jdbc, StripeGateway stripe, AssistantUsage usage,
            @Value("${app.frontend-url}") String frontendUrl) {
        this.jdbc = jdbc;
        this.stripe = stripe;
        this.usage = usage;
        this.settingsUrl = frontendUrl + "/settings?tab=plan";
    }

    public Billing get(UUID userId) {
        Account account = account(userId);
        return new Billing(account.plan(), usage.limitOf("FREE"), usage.limitOf("PRO"),
                stripe.isConfigured() && account.plan().equals("FREE"),
                stripe.isConfigured() && account.stripeCustomerId() != null);
    }

    /** Where to send the user to pay, or to manage the subscription they already have. */
    public String checkout(UUID userId) {
        requireStripe();
        Account account = account(userId);
        String customerId = account.stripeCustomerId();
        if (customerId == null) {
            customerId = stripe.createCustomer(userId.toString(), account.email());
            int saved = jdbc.sql("UPDATE users SET stripe_customer_id = :customer WHERE id = :id")
                    .param("customer", customerId).param("id", userId).update();
            if (saved == 0) {
                // Deleted since we read it. A payment now would belong to nobody.
                throw new BadRequestException("This account no longer exists");
            }
        } else if (stripe.isPaying(customerId)) {
            // Asks Stripe, not users.plan: the webhook for a payment made a moment ago may not be here yet.
            return stripe.portalUrl(customerId, settingsUrl);
        }
        return stripe.checkoutUrl(customerId, settingsUrl + "&checkout=success", settingsUrl);
    }

    public String portal(UUID userId) {
        requireStripe();
        String customerId = jdbc.sql("SELECT stripe_customer_id FROM users WHERE id = :id AND stripe_customer_id IS NOT NULL")
                .param("id", userId).query(String.class).optional()
                .orElseThrow(() -> new BadRequestException("You don't have a subscription to manage"));
        return stripe.portalUrl(customerId, settingsUrl);
    }

    /**
     * Copies the plan from Stripe. Asking for the current state, instead of trusting the event, makes repeated and
     * out-of-order events harmless. The lock is taken first, so an older answer can't overwrite a newer one.
     */
    @Transactional
    public void sync(String customerId) {
        // No user: the account was deleted, or the customer was made by hand in Stripe.
        jdbc.sql("SELECT id FROM users WHERE stripe_customer_id = :customer FOR NO KEY UPDATE")
                .param("customer", customerId).query(UUID.class).optional()
                .ifPresent(userId -> jdbc.sql("UPDATE users SET plan = :plan WHERE id = :id")
                        .param("plan", stripe.isPaying(customerId) ? "PRO" : "FREE")
                        .param("id", userId).update());
    }

    private Account account(UUID userId) {
        return jdbc.sql("SELECT id, email, plan, stripe_customer_id FROM users WHERE id = :id")
                .param("id", userId).query(Account.class).single();
    }

    private void requireStripe() {
        if (!stripe.isConfigured()) {
            throw new BadRequestException("Upgrades aren't available yet");
        }
    }
}
