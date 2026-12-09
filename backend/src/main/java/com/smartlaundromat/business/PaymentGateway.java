package com.smartlaundromat.business;

// The business layer talks to the payment provider only through this interface.
// StripePayments implements it, and the tests replace it with a fake.
public interface PaymentGateway {
    // Creates the customer at the payment provider and returns its customer id.
    String createCustomer(String name, String email, String idempotencyKey);

    // Charges the customer. Returns whether it was paid, plus the provider's payment id.
    Result pay(String method, int amountCents, String currency, String idempotencyKey, String customerId);

    // Refunds part or all of a payment. The idempotency key stops the same refund happening twice.
    void refund(String paymentIntentId, int amountCents, String idempotencyKey);

    // The outcome of a charge.
    record Result(boolean paid, String intentId) {}
}
