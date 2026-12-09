package com.smartlaundromat.business;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.Reservation.Pricing;

// Prices, tax and the rules for a valid time slot. Used by the cart and by checkout,
// so the price shown in the cart and the price charged always come from the same place.
final class Prices {
    // Prices are in cents per 30-minute block. A booking can be at most 8 blocks (4 hours).
    // Ontario HST is 13%, added on top of the machine price.
    static final Pricing PRICING = new Pricing(
            "CAD", 30, Map.of("WASHER", 500, "DRYER", 300), 8, new BigDecimal("0.13"));

    private Prices() {}

    // Checks the times and length of a slot. Returns the number of 30-minute blocks.
    static int validateSlot(Long machineId, Instant startsAt, Instant endsAt) {
        // All three fields are required.
        if (machineId == null || startsAt == null || endsAt == null) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Machine and reservation times are required.");
        }
        // The booking must start in the future and end after it starts.
        if (!startsAt.isAfter(Instant.now()) || !endsAt.isAfter(startsAt)) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a future start time and a valid end time.");
        }
        // The length must be a whole number of 30-minute blocks.
        long blockSeconds = PRICING.blockMinutes() * 60L;
        Duration duration = Duration.between(startsAt, endsAt);
        if (duration.getNano() != 0 || duration.getSeconds() % blockSeconds != 0) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Choose a duration in 30-minute increments.");
        }
        long blocks = duration.getSeconds() / blockSeconds;
        // A booking can be at most four hours.
        if (blocks > PRICING.maxBlocks()) {
            throw new ApplicationException(Reason.INVALID_INPUT, "Reservations can be up to four hours.");
        }
        return (int) blocks;
    }

    // The number of 30-minute blocks between two times that were already checked.
    static int blocks(Instant startsAt, Instant endsAt) {
        return (int) (Duration.between(startsAt, endsAt).getSeconds() / (PRICING.blockMinutes() * 60L));
    }

    // Price before tax = number of blocks x the rate for this machine type.
    static int priceCents(String machineType, int blocks) {
        return blocks * PRICING.blockRatesCents().get(machineType);
    }

    // HST on a price, rounded to the nearest cent with BigDecimal so no cents are lost.
    static int taxCents(int priceCents) {
        return BigDecimal.valueOf(priceCents).multiply(PRICING.taxRate())
                .setScale(0, RoundingMode.HALF_UP).intValueExact();
    }
}
