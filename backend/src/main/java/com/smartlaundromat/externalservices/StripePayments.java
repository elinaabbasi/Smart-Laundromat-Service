package com.smartlaundromat.externalservices;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartlaundromat.business.ApplicationException;
import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.business.PaymentGateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

// Talks to Stripe's test mode. Only test keys (sk_test_ or rk_test_) are accepted,
// so no real money can move.
@Component
class StripePayments implements PaymentGateway {
    private static final Logger log = LoggerFactory.getLogger(StripePayments.class);

    private final String secretKey;
    private final RestClient stripe;

    // Stripe calls give up after 3 seconds to connect or 8 seconds to reply.
    StripePayments(RestClient.Builder builder, @Value("${laundromat.stripe.test-secret-key}") String secretKey) {
        this.secretKey = secretKey.strip();
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(8));
        stripe = builder
                .requestFactory(requests)
                .baseUrl("https://api.stripe.com")
                .defaultHeader("Stripe-Version", "2025-02-24.acacia")
                .build();
    }

    // Creates a Stripe customer so payments can be linked to a person.
    @Override
    public String createCustomer(String name, String email, String idempotencyKey) {
        var fields = new LinkedMultiValueMap<String, String>();
        fields.add("name", name);
        fields.add("email", email);

        try {
            JsonNode customer = postForm("/v1/customers", idempotencyKey, fields)
                    .retrieve()
                    .body(JsonNode.class);
            if (isTestObject(customer) && customer.path("id").asText().startsWith("cus_")) {
                return customer.path("id").asText();
            }
        } catch (RestClientException error) {
            log.error("Stripe call to /v1/customers failed: {}", error.getMessage());
            // The request itself failed, for example a timeout.
            throw stripeUnavailable();
        }
        // Stripe replied, but not with a valid test customer.
        throw stripeUnavailable();
    }

    // Charges the test card. A 402 reply means the card was declined, which is a normal outcome.
    // Any other unexpected reply is an error.
    @Override
    public Result pay(String method, int amountCents, String currency, String idempotencyKey, String customerId) {
        // Stripe wants the amount in cents and the currency in lowercase.
        String stripeCurrency = currency.toLowerCase(Locale.ROOT);
        var fields = new LinkedMultiValueMap<String, String>();
        fields.add("amount", Integer.toString(amountCents));
        fields.add("currency", stripeCurrency);
        fields.add("payment_method", method);
        fields.add("customer", customerId);
        fields.add("payment_method_types[]", "card");
        // Take the money right away (automatic capture) and confirm the payment in the same request.
        fields.add("capture_method", "automatic");
        fields.add("confirm", "true");

        try {
            return postForm("/v1/payment_intents", idempotencyKey, fields)
                    // Read the reply ourselves, because a declined card comes back as HTTP 402.
                    .exchange((request, response) -> {
                        // 402 with a card_error means the card was declined. That is a normal result, not a failure.
                        if (response.getStatusCode().value() == 402) {
                            JsonNode error = response.bodyTo(JsonNode.class);
                            if (error != null && "card_error".equals(error.path("error").path("type").asText())) {
                                JsonNode intent = error.path("error").path("payment_intent");
                                String id = intent.isMissingNode() || intent.isNull()
                                        ? null : testIntentId(intent, amountCents, stripeCurrency);
                                return new Result(false, id);
                            }
                        // The charge went through. Check it succeeded for exactly the amount we asked for.
                        } else if (response.getStatusCode().is2xxSuccessful()) {
                            JsonNode intent = response.bodyTo(JsonNode.class);
                            String id = testIntentId(intent, amountCents, stripeCurrency);
                            if ("succeeded".equals(intent.path("status").asText())
                                    && intent.path("amount_received").asInt() == amountCents) {
                                return new Result(true, id);
                            }
                        }
                        // Any other reply is treated as a Stripe failure.
                        throw stripeUnavailable();
                    });
        } catch (RestClientException error) {
            log.error("Stripe call to /v1/payment_intents failed: {}", error.getMessage());
            // The request itself failed, for example a timeout.
            throw stripeUnavailable();
        }
    }

    // Refunds part of a payment: one reservation's share of its order.
    @Override
    public void refund(String paymentIntentId, int amountCents, String idempotencyKey) {
        var fields = new LinkedMultiValueMap<String, String>();
        fields.add("payment_intent", paymentIntentId);
        fields.add("amount", Integer.toString(amountCents));

        try {
            postForm("/v1/refunds", idempotencyKey, fields).retrieve().toBodilessEntity();
        } catch (RestClientException error) {
            log.error("Stripe call to /v1/refunds failed: {}", error.getMessage());
            // The request itself failed, for example a timeout.
            throw stripeUnavailable();
        }
    }

    // Builds a Stripe request. Refuses to run unless a test key is set.
    private RestClient.RequestBodySpec postForm(
            String path, String idempotencyKey, LinkedMultiValueMap<String, String> fields) {
        if (!secretKey.startsWith("sk_test_") && !secretKey.startsWith("rk_test_")) {
            throw new ApplicationException(Reason.PAYMENT_NOT_CONFIGURED, "Configure a Stripe sandbox key.");
        }
        // The secret key goes in the Authorization header.
        // The idempotency key lets Stripe ignore a request that is sent twice.
        return stripe.post()
                .uri(path)
                .headers(headers -> headers.setBearerAuth(secretKey))
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(fields);
    }

    // True only for Stripe test-mode objects (livemode is false).
    private static boolean isTestObject(JsonNode object) {
        return object != null && object.path("livemode").isBoolean() && !object.path("livemode").asBoolean();
    }

    // Checks that Stripe's reply matches what we asked for, and returns the payment id.
    private static String testIntentId(JsonNode intent, int amountCents, String currency) {
        if (isTestObject(intent)
                && intent.path("amount").asInt() == amountCents
                && currency.equals(intent.path("currency").asText())) {
            String id = intent.path("id").asText();
            if (id.startsWith("pi_")) return id;
        }
        // The reply did not match what we asked for.
        throw stripeUnavailable();
    }

    // Same error for every Stripe failure.
    private static ApplicationException stripeUnavailable() {
        return new ApplicationException(Reason.PAYMENT_PROVIDER_ERROR, "Could not complete the Stripe test payment.");
    }
}
