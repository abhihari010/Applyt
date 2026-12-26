package com.apptracker.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.apptracker.billing.BillingService;
import com.apptracker.billing.StripeGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/billing")
public class BillingController {

    /** Public and without the CSRF header, because Stripe calls it. The signature protects it instead. */
    public static final String WEBHOOK = "/api/billing/webhook";

    private final BillingService billing;
    private final StripeGateway stripe;
    private final ObjectMapper json;

    public BillingController(BillingService billing, StripeGateway stripe, ObjectMapper json) {
        this.billing = billing;
        this.stripe = stripe;
        this.json = json;
    }

    @GetMapping
    public ResponseEntity<BillingService.Billing> get(@AuthenticationPrincipal UUID userId) {
        return ResponseEntity.ok(billing.get(userId));
    }

    @PostMapping("/checkout")
    public ResponseEntity<Map<String, String>> checkout(@AuthenticationPrincipal UUID userId) {
        return ResponseEntity.ok(Map.of("url", billing.checkout(userId)));
    }

    @PostMapping("/portal")
    public ResponseEntity<Map<String, String>> portal(@AuthenticationPrincipal UUID userId) {
        return ResponseEntity.ok(Map.of("url", billing.portal(userId)));
    }

    /** If this fails, Stripe sends the event again later. */
    @PostMapping("/webhook")
    public ResponseEntity<Void> webhook(@RequestBody byte[] body,
            @RequestHeader(name = "Stripe-Signature", required = false) String signature) throws IOException {
        // The signature covers the exact bytes, so check it before parsing.
        if (!stripe.isFromStripe(new String(body, StandardCharsets.UTF_8), signature)) {
            return ResponseEntity.badRequest().build();
        }
        JsonNode event = json.readTree(body);
        if (event.path("type").asText().startsWith("customer.subscription.")) {
            billing.sync(event.at("/data/object/customer").asText());
        }
        return ResponseEntity.ok().build();
    }
}
