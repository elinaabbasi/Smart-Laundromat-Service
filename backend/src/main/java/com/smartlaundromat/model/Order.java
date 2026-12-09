package com.smartlaundromat.model;

import java.time.OffsetDateTime;
import java.util.List;

// An order: the record of one checkout. It keeps the prices that were charged, so later rate
// changes do not change it. Each line is one reservation.
public record Order(long id, String orderNumber, String status, OffsetDateTime createdAt,
                    int subtotalCents, int taxCents, int totalCents, String currency, List<Line> lines) {

    // One booked slot in the order, with the price and tax it was charged and where it stands now.
    public record Line(long reservationId, String machine, OffsetDateTime startsAt, OffsetDateTime endsAt,
                       String status, int priceCents, int taxCents, String paymentStatus) {}

    // The states an order can be in. An order is created before the card is charged, so creating
    // an order does not mean it was paid.
    // PENDING_PAYMENT -> PAID: Stripe accepted the payment.
    // PENDING_PAYMENT -> PAYMENT_FAILED: the card was declined. The cart is kept so the customer can retry.
    // PAID and PAYMENT_FAILED are final. Cancelling a reservation later refunds just that line.
    public enum Status {
        PENDING_PAYMENT, PAID, PAYMENT_FAILED;

        // True if an order in this state may move to the next state.
        public boolean canMoveTo(Status next) {
            return this == PENDING_PAYMENT && (next == PAID || next == PAYMENT_FAILED);
        }
    }

    // The human-readable order number shown to customers, for example SL-000042.
    public static String number(long id) {
        return "SL-%06d".formatted(id);
    }
}
