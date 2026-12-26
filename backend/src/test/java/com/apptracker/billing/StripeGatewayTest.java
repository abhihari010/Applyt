package com.apptracker.billing;

import com.stripe.StripeClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real Stripe client against a local stand-in for its API. */
class StripeGatewayTest {

    private final Map<String, String> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new ArrayList<>();
    private final List<String> idempotencyKeys = new ArrayList<>();
    private HttpServer server;
    private StripeGateway gateway;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            requests.add(request + " " + URLDecoder.decode(query == null ? body : query, StandardCharsets.UTF_8));
            idempotencyKeys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            String answer = answers.get(request);
            byte[] bytes = (answer == null ? "{\"error\": {\"message\": \"no\"}}" : answer).getBytes(StandardCharsets.UTF_8);
            int status = answer == null ? 400 : answer.startsWith("{\"error\"") ? 404 : 200;
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        gateway = new StripeGateway(StripeClient.builder().setApiKey("sk_test_fake")
                .setApiBase("http://127.0.0.1:" + server.getAddress().getPort()).build(), "price_1", "whsec_1");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static String list(String items) {
        return "{\"object\": \"list\", \"data\": [" + items + "]}";
    }

    private boolean isPayingWhen(String status) {
        answers.put("GET /v1/subscriptions", list("{\"object\": \"subscription\", \"status\": \"" + status + "\"}"));
        return gateway.isPaying("cus_1");
    }

    @Test
    void onlyAWorkingSubscriptionCountsAsPaying() {
        assertThat(List.of("active", "trialing", "past_due")).allMatch(this::isPayingWhen);
        assertThat(List.of("incomplete", "unpaid", "paused", "canceled")).noneMatch(this::isPayingWhen);
        assertThat(requests).allMatch(request -> request.contains("customer=cus_1"));
    }

    @Test
    void checkoutSubscribesTheCustomerToThePriceAndIsReusedWhileOpen() {
        answers.put("GET /v1/checkout/sessions", list(""));
        answers.put("POST /v1/checkout/sessions", "{\"url\": \"https://new.test\"}");
        assertThat(gateway.checkoutUrl("cus_1", "https://ok.test", "https://back.test")).isEqualTo("https://new.test");
        assertThat(requests.get(1)).contains("mode=subscription", "customer=cus_1", "line_items[0][price]=price_1",
                "line_items[0][quantity]=1", "success_url=https://ok.test", "cancel_url=https://back.test");

        assertThat(idempotencyKeys.get(1)).startsWith("checkout-cus_1-");

        answers.put("GET /v1/checkout/sessions", list("{\"url\": \"https://open.test\"}"));
        assertThat(gateway.checkoutUrl("cus_1", "https://ok.test", "https://back.test")).isEqualTo("https://open.test");
        assertThat(requests.get(2)).contains("status=open", "customer=cus_1");
        assertThat(requests).hasSize(3);
    }

    @Test
    void createsAndDeletesTheCustomerAndOpensThePortal() {
        answers.put("POST /v1/customers", "{\"id\": \"cus_9\"}");
        answers.put("DELETE /v1/customers/cus_9", "{\"id\": \"cus_9\", \"deleted\": true}");
        answers.put("POST /v1/billing_portal/sessions", "{\"url\": \"https://portal.test\"}");

        assertThat(gateway.createCustomer("user-1", "a@example.com")).isEqualTo("cus_9");
        assertThat(requests.get(0)).contains("email=a@example.com", "metadata[userId]=user-1");
        assertThat(idempotencyKeys.get(0)).isEqualTo("customer-user-1");
        assertThat(gateway.portalUrl("cus_9", "https://back.test")).isEqualTo("https://portal.test");
        gateway.deleteCustomer("cus_9");
        assertThatThrownBy(() -> gateway.deleteCustomer("cus_unknown")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void deletingACustomerStripeDoesNotKnowIsFine() {
        answers.put("DELETE /v1/customers/cus_gone",
                "{\"error\": {\"type\": \"invalid_request_error\", \"code\": \"resource_missing\"}}");
        gateway.deleteCustomer("cus_gone");
        assertThat(requests).hasSize(1);
    }

    @Test
    void withoutSettingsItIsOffAndTrustsNoWebhook() {
        StripeGateway off = new StripeGateway("", "", "");
        assertThat(off.isConfigured()).isFalse();
        assertThat(off.isFromStripe("{}", "t=1,v1=abc")).isFalse();
        assertThat(new StripeGateway("sk_test_fake", "price_1", "").isConfigured()).isFalse();
    }
}
