package com.smartlaundromat.model;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

// The customer's shopping cart, with prices worked out on the server from the current rates.
// available is false for an item that can no longer be booked (the machine went out of service,
// the slot was taken, or the time has passed). Checkout refuses a cart with such an item.
public record Cart(List<Item> items, int subtotalCents, int taxCents, int totalCents, String currency) {
    // One machine for one time slot, and its price before tax.
    public record Item(long id, long machineId, String machine, String machineType,
                       OffsetDateTime startsAt, OffsetDateTime endsAt, int priceCents, boolean available) {}

    // What the customer sends to add a slot to the cart. No price: the server decides it.
    public record ItemRequest(Long machineId, Instant startsAt, Instant endsAt) {}

    // What the customer sends to check out: which Stripe test card to use.
    public record CheckoutRequest(String testPaymentMethod) {}
}
