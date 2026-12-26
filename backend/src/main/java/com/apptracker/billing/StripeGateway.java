package com.apptracker.billing;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.stripe.StripeClient;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.SubscriptionListParams;
import com.stripe.param.checkout.SessionCreateParams;
import com.stripe.param.checkout.SessionListParams;

/** Every call to Stripe. A failed call throws IllegalStateException. */
@Component
public class StripeGateway {

    // Stripe retries a failed renewal for a while (past_due). The user keeps Pro until it gives up.
    private static final Set<String> PAYING = Set.of("active", "trialing", "past_due");

    private final StripeClient stripe;
    private final String priceId;
    private final String webhookSecret;

    @Autowired
    public StripeGateway(@Value("${stripe.secret-key}") String secretKey, @Value("${stripe.price-id}") String priceId,
            @Value("${stripe.webhook-secret}") String webhookSecret) {
        this(secretKey.isBlank() ? null : StripeClient.builder().setApiKey(secretKey)
                .setConnectTimeout(5_000).setReadTimeout(20_000).build(), priceId, webhookSecret);
    }

    StripeGateway(StripeClient stripe, String priceId, String webhookSecret) {
        this.stripe = stripe;
        this.priceId = priceId;
        this.webhookSecret = webhookSecret;
    }

    /** Needs all three settings: without the webhook secret, people could pay and never get Pro. */
    public boolean isConfigured() {
        return stripe != null && !priceId.isBlank() && !webhookSecret.isBlank();
    }

    /** Two clicks at once get the same customer, because Stripe repeats its answer for a key it has seen. */
    public String createCustomer(String userId, String email) {
        return call(() -> stripe.v1().customers().create(CustomerCreateParams.builder()
                .setEmail(email).putMetadata("userId", userId).build(),
                idempotencyKey("customer-" + userId)).getId());
    }

    /** Also cancels the customer's subscriptions at once. Fine if Stripe has no such customer: nothing to cancel. */
    public void deleteCustomer(String customerId) {
        call(() -> {
            try {
                return stripe.v1().customers().delete(customerId);
            } catch (InvalidRequestException e) {
                // Any other error could mean they're still being charged.
                if ("resource_missing".equals(e.getCode())) {
                    return null;
                }
                throw e;
            }
        });
    }

    public boolean isPaying(String customerId) {
        return call(() -> stripe.v1().subscriptions().list(SubscriptionListParams.builder()
                .setCustomer(customerId).setLimit(100L).build()).getData().stream()
                .anyMatch(subscription -> PAYING.contains(subscription.getStatus())));
    }

    /** Reuses a checkout that's still open, so someone with two tabs can't pay twice. */
    public String checkoutUrl(String customerId, String successUrl, String cancelUrl) {
        return call(() -> {
            var open = stripe.v1().checkout().sessions().list(SessionListParams.builder()
                    .setCustomer(customerId).setStatus(SessionListParams.Status.OPEN).setLimit(1L).build()).getData();
            if (!open.isEmpty()) {
                return open.get(0).getUrl();
            }
            return stripe.v1().checkout().sessions().create(SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                    .setCustomer(customerId)
                    .addLineItem(SessionCreateParams.LineItem.builder().setPrice(priceId).setQuantity(1L).build())
                    .setSuccessUrl(successUrl)
                    .setCancelUrl(cancelUrl)
                    .build(),
                    // For two clicks at once, which both find no open checkout. By the minute, so that someone who
                    // pays, cancels and comes back gets a new one.
                    idempotencyKey("checkout-" + customerId + "-" + Instant.now().truncatedTo(ChronoUnit.MINUTES)))
                    .getUrl();
        });
    }

    private static RequestOptions idempotencyKey(String key) {
        return RequestOptions.builder().setIdempotencyKey(key).build();
    }

    /** Stripe's page for cancelling, changing the card and seeing invoices. */
    public String portalUrl(String customerId, String returnUrl) {
        return call(() -> stripe.v1().billingPortal().sessions()
                .create(com.stripe.param.billingportal.SessionCreateParams.builder()
                        .setCustomer(customerId).setReturnUrl(returnUrl).build()).getUrl());
    }

    /** Whether Stripe sent this webhook. Always false without a secret, since anyone could sign with a blank one. */
    public boolean isFromStripe(String payload, String signature) {
        if (webhookSecret.isBlank() || signature == null) {
            return false;
        }
        try {
            return Webhook.Signature.verifyHeader(payload, signature, webhookSecret, Webhook.DEFAULT_TOLERANCE);
        } catch (SignatureVerificationException e) {
            return false;
        }
    }

    private interface Call<T> {
        T run() throws StripeException;
    }

    private <T> T call(Call<T> call) {
        if (stripe == null) {
            throw new IllegalStateException("Stripe isn't configured");
        }
        try {
            return call.run();
        } catch (StripeException e) {
            throw new IllegalStateException("A Stripe request failed", e);
        }
    }
}
