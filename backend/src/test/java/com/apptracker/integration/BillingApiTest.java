package com.apptracker.integration;

import com.apptracker.model.User;
import com.stripe.net.Webhook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real signature checks and database. The calls to Stripe itself are faked. */
class BillingApiTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;

    private final String customer = "cus_" + UUID.randomUUID();
    private User user;

    @BeforeEach
    void setUp() {
        user = verifiedUser();
        doReturn(customer).when(stripe).createCustomer(anyString(), anyString());
        doReturn("https://checkout.test").when(stripe).checkoutUrl(eq(customer), anyString(), anyString());
        doReturn("https://portal.test").when(stripe).portalUrl(eq(customer), anyString());
        paying(false);
    }

    private void paying(boolean paying) {
        doReturn(paying).when(stripe).isPaying(customer);
    }

    private ResultActions checkout() throws Exception {
        return mvc.perform(as(user, post("/api/billing/checkout")));
    }

    private ResultActions webhook(String type, String secret) throws Exception {
        String body = "{\"type\": \"" + type + "\", \"data\": {\"object\": {\"customer\": \"" + customer + "\"}}}";
        // As Stripe sends it: no cookie and no CSRF header.
        return mvc.perform(post("/api/billing/webhook").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("Stripe-Signature", Webhook.Signature.generateSignatureHeader(body, secret)));
    }

    private String plan() {
        return jdbc.queryForObject("SELECT plan FROM users WHERE id = ?", String.class, user.getId());
    }

    @Test
    void theWebhookFollowsTheSubscriptionInStripe() throws Exception {
        checkout().andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://checkout.test"));
        assertThat(plan()).isEqualTo("FREE");

        paying(true);
        webhook("customer.subscription.created", STRIPE_WEBHOOK_SECRET).andExpect(status().isOk());
        assertThat(plan()).isEqualTo("PRO");
        mvc.perform(as(user, get("/api/billing"))).andExpect(jsonPath("$.plan").value("PRO"))
                .andExpect(jsonPath("$.canUpgrade").value(false)).andExpect(jsonPath("$.canManage").value(true));

        // An old event arriving late changes nothing, because the plan comes from Stripe's current state.
        webhook("customer.subscription.deleted", STRIPE_WEBHOOK_SECRET).andExpect(status().isOk());
        assertThat(plan()).isEqualTo("PRO");

        paying(false);
        webhook("customer.subscription.deleted", STRIPE_WEBHOOK_SECRET).andExpect(status().isOk());
        assertThat(plan()).isEqualTo("FREE");
    }

    @Test
    void aForgedWebhookIsRefused() throws Exception {
        checkout();
        paying(true);

        webhook("customer.subscription.created", "whsec_wrong").andExpect(status().isBadRequest());
        mvc.perform(post("/api/billing/webhook").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());

        assertThat(plan()).isEqualTo("FREE");
    }

    @Test
    void aFailedSyncAsksStripeToSendTheEventAgain() throws Exception {
        checkout();
        doThrow(new IllegalStateException("down")).when(stripe).isPaying(customer);

        webhook("customer.subscription.created", STRIPE_WEBHOOK_SECRET).andExpect(status().isInternalServerError());
    }

    @Test
    void someoneAlreadyPayingIsNotSentToPayAgain() throws Exception {
        checkout();
        paying(true); // The webhook hasn't arrived, so the plan still says FREE.

        checkout().andExpect(jsonPath("$.url").value("https://portal.test"));
        verify(stripe, times(1)).createCustomer(eq(user.getId().toString()), anyString());
    }

    @Test
    void waitingForStripeHoldsNoDatabaseConnection() throws Exception {
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return customer;
        }).when(stripe).createCustomer(anyString(), anyString());
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return "https://portal.test";
        }).when(stripe).portalUrl(eq(customer), anyString());

        checkout().andExpect(status().isOk());
        mvc.perform(as(user, post("/api/billing/portal"))).andExpect(status().isOk());
    }

    @Test
    void anAccountDeletedDuringCheckoutGetsNoPaymentPage() throws Exception {
        doAnswer(call -> {
            jdbc.update("DELETE FROM users WHERE id = ?", user.getId());
            return customer;
        }).when(stripe).createCustomer(anyString(), anyString());

        checkout().andExpect(status().isBadRequest());
        verify(stripe, never()).checkoutUrl(any(), any(), any());
    }

    @Test
    void portalNeedsASubscription() throws Exception {
        mvc.perform(as(user, post("/api/billing/portal"))).andExpect(status().isBadRequest());
        checkout();
        mvc.perform(as(user, post("/api/billing/portal"))).andExpect(jsonPath("$.url").value("https://portal.test"));
    }

    @Test
    void billingNeedsASignedInUser() throws Exception {
        mvc.perform(browser(get("/api/billing"))).andExpect(status().isUnauthorized());
        mvc.perform(browser(post("/api/billing/checkout"))).andExpect(status().isUnauthorized());
    }

    @Test
    void deletingTheAccountStopsTheSubscriptionOrDeletesNothing() throws Exception {
        checkout();
        doThrow(new IllegalStateException("down")).when(stripe).deleteCustomer(customer);
        mvc.perform(as(user, delete("/api/auth/account"))).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("cancel your subscription")));
        assertThat(users.existsById(user.getId())).isTrue();

        doNothing().when(stripe).deleteCustomer(customer);
        mvc.perform(as(user, delete("/api/auth/account"))).andExpect(status().isOk());
        assertThat(users.existsById(user.getId())).isFalse();
        verify(stripe, times(2)).deleteCustomer(customer);
    }

    @Test
    void deletingAnAccountThatNeverPaidDoesNotNeedStripe() throws Exception {
        mvc.perform(as(user, delete("/api/auth/account"))).andExpect(status().isOk());
        verify(stripe, never()).deleteCustomer(any());
    }
}
