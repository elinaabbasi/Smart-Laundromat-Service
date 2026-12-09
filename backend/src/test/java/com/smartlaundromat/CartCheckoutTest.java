package com.smartlaundromat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentCaptor.forClass;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.jayway.jsonpath.JsonPath;
import com.smartlaundromat.model.Order;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

// Tests for the shopping cart, checkout and orders (lecture 7).
@DisplayName("Cart, checkout and orders")
class CartCheckoutTest extends ApiTest {
    private static final String CUSTOMER = "cart.customer@example.com";
    private static final String OTHER = "cart.other@example.com";

    private long washer;
    private long dryer;
    private Instant start;

    @BeforeEach
    void setup() {
        addCustomer(CUSTOMER);
        addCustomer(OTHER);
        washer = addMachine("Cart Washer", "WASHER", "AVAILABLE");
        dryer = addMachine("Cart Dryer", "DRYER", "AVAILABLE");
        start = tomorrow();
    }

    private Instant plus(int minutes) {
        return start.plus(minutes, ChronoUnit.MINUTES);
    }

    private ResultActions cart(String email) throws Exception {
        return api.perform(get("/api/cart").with(user(email).roles("CUSTOMER")));
    }

    private ResultActions orders(String email) throws Exception {
        return api.perform(get("/api/orders").with(user(email).roles("CUSTOMER")));
    }

    private long firstItemId(String email) throws Exception {
        String body = cart(email).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.items[0].id")).longValue();
    }

    private long count(String sql, String email) {
        return database.sql(sql).param("email", email).query(Long.class).single();
    }

    // A washer hour ($10.00) and a dryer half hour ($3.00) in the cart.
    private void fillCart() throws Exception {
        addToCart(CUSTOMER, washer, start, plus(60)).andExpect(status().isCreated());
        addToCart(CUSTOMER, dryer, plus(60), plus(90)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("CART-01: Adding slots returns the cart with server prices, 13% HST and the total")
    void addShowsPricesAndTax() throws Exception {
        addToCart(CUSTOMER, washer, start, plus(60))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].machine").value("Cart Washer"))
                .andExpect(jsonPath("$.items[0].priceCents").value(1000))
                .andExpect(jsonPath("$.items[0].available").value(true));
        addToCart(CUSTOMER, dryer, plus(60), plus(90)).andExpect(status().isCreated());

        cart(CUSTOMER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.subtotalCents").value(1300))
                .andExpect(jsonPath("$.taxCents").value(169))
                .andExpect(jsonPath("$.totalCents").value(1469))
                .andExpect(jsonPath("$.currency").value("CAD"));
    }

    @Test
    @DisplayName("CART-02: The cart is saved in the database for the customer, and each customer only sees their own")
    void cartIsSavedPerCustomer() throws Exception {
        fillCart();

        assertThat(count("""
                SELECT COUNT(*) FROM cart_items i JOIN carts c ON c.id = i.cart_id
                JOIN customers u ON u.id = c.customer_id WHERE u.email = :email
                """, CUSTOMER)).isEqualTo(2);
        cart(OTHER).andExpect(jsonPath("$.items", hasSize(0))).andExpect(jsonPath("$.totalCents").value(0));
    }

    @Test
    @DisplayName("CART-03: Checkout makes one order and one Stripe payment for the total, books every slot and empties the cart")
    void checkoutMakesOneOrder() throws Exception {
        fillCart();

        String body = checkout(CUSTOMER, "pm_card_visa")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.subtotalCents").value(1300))
                .andExpect(jsonPath("$.taxCents").value(169))
                .andExpect(jsonPath("$.totalCents").value(1469))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andReturn().getResponse().getContentAsString();
        long orderId = ((Number) JsonPath.read(body, "$.id")).longValue();
        assertThat((String) JsonPath.read(body, "$.orderNumber")).isEqualTo(Order.number(orderId));

        verify(stripe, times(1)).pay(eq("pm_card_visa"), eq(1469), eq("CAD"), any(), any());
        assertThat(count("""
                SELECT COUNT(*) FROM reservations r JOIN customers c ON c.id = r.customer_id
                WHERE c.email = :email AND r.status = 'Confirmed' AND r.order_id IS NOT NULL
                """, CUSTOMER)).isEqualTo(2);
        // Each reservation records its own share: $10.00 + $1.30 and $3.00 + $0.39.
        assertThat(database.sql("""
                SELECT p.amount_cents FROM reservation_payments p JOIN reservations r ON r.id = p.reservation_id
                WHERE r.order_id = :order ORDER BY p.amount_cents
                """).param("order", orderId).query(Integer.class).list()).containsExactly(339, 1130);
        cart(CUSTOMER).andExpect(jsonPath("$.items", hasSize(0)));

        orders(CUSTOMER)
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].orderNumber").value(Order.number(orderId)))
                .andExpect(jsonPath("$[0].totalCents").value(1469))
                .andExpect(jsonPath("$[0].lines", hasSize(2)));
        orders(OTHER).andExpect(jsonPath("$", hasSize(0)));
        api.perform(get("/api/reservations").with(user(CUSTOMER).roles("CUSTOMER")))
                .andExpect(jsonPath("$.reservations[0].orderNumber").value(Order.number(orderId)));
    }

    @Test
    @DisplayName("CART-04: A customer can remove their own cart items, but not another customer's (404)")
    void removeItems() throws Exception {
        fillCart();
        long itemId = firstItemId(CUSTOMER);

        api.perform(delete("/api/cart/items/{id}", itemId).with(user(OTHER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isNotFound());
        api.perform(delete("/api/cart/items/{id}", itemId).with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        api.perform(delete("/api/cart").with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isNoContent());
        cart(CUSTOMER).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("CART-05: The same slot is only added once; an overlapping slot on the same machine is refused")
    void duplicatesAndOverlaps() throws Exception {
        addToCart(CUSTOMER, washer, start, plus(60)).andExpect(status().isCreated());
        addToCart(CUSTOMER, washer, start, plus(60)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.items", hasSize(1)));
        addToCart(CUSTOMER, washer, plus(30), plus(90))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("already in your cart")));
        // Back-to-back slots do not overlap.
        addToCart(CUSTOMER, washer, plus(60), plus(90)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    @DisplayName("CART-06: Adding checks the slot: bad times 400, unknown machine 404, unavailable or booked 409")
    void addValidatesTheSlot() throws Exception {
        long broken = addMachine("Cart Broken", "WASHER", "OUT_OF_SERVICE");
        reserve(OTHER, dryer, start, plus(30)).andExpect(status().isCreated());

        addToCart(CUSTOMER, washer, start, plus(45)).andExpect(status().isBadRequest());
        addToCart(CUSTOMER, washer, start.minus(2, ChronoUnit.DAYS), plus(30)).andExpect(status().isBadRequest());
        addToCart(CUSTOMER, 999_999_999L, start, plus(30)).andExpect(status().isNotFound());
        addToCart(CUSTOMER, broken, start, plus(30)).andExpect(status().isConflict());
        addToCart(CUSTOMER, dryer, start, plus(30))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("This machine is already booked for the selected time."));
        cart(CUSTOMER).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("CART-07: Checkout checks the cart again: a machine that went out of service stops it, and nothing is charged")
    void checkoutRevalidatesMachines() throws Exception {
        fillCart();
        database.sql("UPDATE machines SET status = 'OUT_OF_SERVICE' WHERE id = :id").param("id", dryer).update();

        // The cart shows the item as unavailable and leaves it out of the total.
        cart(CUSTOMER)
                .andExpect(jsonPath("$.items[?(@.machine == 'Cart Dryer')].available").value(false))
                .andExpect(jsonPath("$.totalCents").value(1130));
        checkout(CUSTOMER, "pm_card_visa")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("Cart Dryer")))
                .andExpect(jsonPath("$.detail", containsString("Remove it from your cart")));

        verify(stripe, never()).pay(any(), anyInt(), any(), any(), any());
        assertThat(count("SELECT COUNT(*) FROM orders o JOIN customers c ON c.id = o.customer_id WHERE c.email = :email",
                CUSTOMER)).isZero();
    }

    @Test
    @DisplayName("CART-08: If someone else books a slot first, checkout is refused and nothing is booked or charged")
    void checkoutRefusesTakenSlot() throws Exception {
        fillCart();
        reserve(OTHER, washer, start, plus(30)).andExpect(status().isCreated());

        checkout(CUSTOMER, "pm_card_visa")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("Cart Washer")));

        verify(stripe, times(1)).pay(any(), anyInt(), any(), any(), any());
        assertThat(count("""
                SELECT COUNT(*) FROM reservations r JOIN customers c ON c.id = r.customer_id WHERE c.email = :email
                """, CUSTOMER)).isZero();
    }

    @Test
    @DisplayName("CART-09: A declined card returns 402, saves the order as PAYMENT_FAILED and keeps the cart for a retry")
    void declinedKeepsCart() throws Exception {
        fillCart();

        checkout(CUSTOMER, DECLINED_CARD).andExpect(status().isPaymentRequired());

        assertThat(database.sql("""
                SELECT o.status FROM orders o JOIN customers c ON c.id = o.customer_id WHERE c.email = :email
                """).param("email", CUSTOMER).query(String.class).single()).isEqualTo("PAYMENT_FAILED");
        cart(CUSTOMER).andExpect(jsonPath("$.items", hasSize(2)));
        orders(CUSTOMER).andExpect(jsonPath("$", hasSize(0)));

        checkout(CUSTOMER, "pm_card_visa").andExpect(status().isCreated());
        orders(CUSTOMER).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    @DisplayName("CART-10: Checking out an empty cart returns 409 and charges nothing")
    void emptyCart() throws Exception {
        checkout(CUSTOMER, "pm_card_visa")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Your cart is empty."));
        verify(stripe, never()).pay(any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("CART-11: A cart holds at most 10 bookings")
    void cartLimit() throws Exception {
        for (int slot = 0; slot < 10; slot++) {
            addToCart(CUSTOMER, washer, plus(slot * 30), plus(slot * 30 + 30)).andExpect(status().isCreated());
        }
        addToCart(CUSTOMER, dryer, start, plus(30))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("up to 10")));
    }

    @Test
    @DisplayName("CART-12: Cancelling one reservation of an order refunds only that reservation's share")
    void cancelRefundsOneLine() throws Exception {
        fillCart();
        String body = checkout(CUSTOMER, "pm_card_visa").andReturn().getResponse().getContentAsString();
        java.util.List<Number> ids = JsonPath.read(body, "$.lines[?(@.machine == 'Cart Washer')].reservationId");
        long washerReservation = ids.get(0).longValue();

        api.perform(post("/api/reservations/{id}/cancel", washerReservation)
                        .with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isOk());

        verify(stripe).refund("pi_test_paid", 1130, "refund-pi_test_paid-" + washerReservation);
        orders(CUSTOMER)
                .andExpect(jsonPath("$[0].lines[?(@.machine == 'Cart Washer')].status").value("Cancelled"))
                .andExpect(jsonPath("$[0].lines[?(@.machine == 'Cart Washer')].paymentStatus").value("REFUNDED"))
                .andExpect(jsonPath("$[0].lines[?(@.machine == 'Cart Dryer')].status").value("Confirmed"))
                .andExpect(jsonPath("$[0].lines[?(@.machine == 'Cart Dryer')].paymentStatus").value("SUCCEEDED"));
    }

    @Test
    @DisplayName("CART-13: Only signed-in customers can use the cart and orders, and changes need a CSRF token")
    void onlyCustomers() throws Exception {
        api.perform(get("/api/cart")).andExpect(status().isUnauthorized());
        api.perform(get("/api/orders").with(user("admin@example.com").roles("ADMIN"))).andExpect(status().isForbidden());
        api.perform(get("/api/cart").with(user("admin@example.com").roles("ADMIN"))).andExpect(status().isForbidden());
        api.perform(post("/api/cart/checkout").with(user(CUSTOMER).roles("CUSTOMER"))
                        .contentType("application/json").content("{\"testPaymentMethod\":\"pm_card_visa\"}"))
                .andExpect(status().isForbidden());
        api.perform(delete("/api/cart").with(user(CUSTOMER).roles("CUSTOMER"))).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("CART-14: The order keeps the price and tax charged for each reservation")
    void orderKeepsPrices() throws Exception {
        fillCart();
        checkout(CUSTOMER, "pm_card_visa").andExpect(status().isCreated());

        assertThat(database.sql("""
                SELECT r.price_cents || '+' || r.tax_cents FROM reservations r
                JOIN customers c ON c.id = r.customer_id WHERE c.email = :email ORDER BY r.price_cents
                """).param("email", CUSTOMER).query(String.class).list()).containsExactly("300+39", "1000+130");
    }

    @Test
    @DisplayName("CART-15: Order state machine: PENDING_PAYMENT can become PAID or PAYMENT_FAILED, and those are final")
    void orderStateMachine() {
        assertThat(Order.Status.PENDING_PAYMENT.canMoveTo(Order.Status.PAID)).isTrue();
        assertThat(Order.Status.PENDING_PAYMENT.canMoveTo(Order.Status.PAYMENT_FAILED)).isTrue();
        for (Order.Status from : new Order.Status[] {Order.Status.PAID, Order.Status.PAYMENT_FAILED}) {
            for (Order.Status to : Order.Status.values()) {
                assertThat(from.canMoveTo(to)).isFalse();
            }
        }
    }

    @Test
    @DisplayName("CART-16: Booking a slot again after cancelling it is charged again (new Stripe idempotency key)")
    void rebookAfterCancelIsCharged() throws Exception {
        addToCart(CUSTOMER, washer, start, plus(60)).andExpect(status().isCreated());
        String body = checkout(CUSTOMER, "pm_card_visa").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long reservationId = ((Number) JsonPath.read(body, "$.lines[0].reservationId")).longValue();
        api.perform(post("/api/reservations/{id}/cancel", reservationId)
                        .with(user(CUSTOMER).roles("CUSTOMER")).with(csrf()))
                .andExpect(status().isOk());

        // The same slot, the same card, the same day.
        addToCart(CUSTOMER, washer, start, plus(60)).andExpect(status().isCreated());
        checkout(CUSTOMER, "pm_card_visa").andExpect(status().isCreated());

        var keys = forClass(String.class);
        verify(stripe, times(2)).pay(eq("pm_card_visa"), eq(1130), eq("CAD"), keys.capture(), any());
        assertThat(keys.getAllValues().get(0)).isNotEqualTo(keys.getAllValues().get(1));
    }

    @Test
    @DisplayName("CART-17: Retrying the same cart with the same card reuses the key, so Stripe cannot charge twice")
    void retrySameCartReusesKey() throws Exception {
        fillCart();
        checkout(CUSTOMER, DECLINED_CARD).andExpect(status().isPaymentRequired());
        checkout(CUSTOMER, DECLINED_CARD).andExpect(status().isPaymentRequired());

        var keys = forClass(String.class);
        verify(stripe, times(2)).pay(eq(DECLINED_CARD), anyInt(), any(), keys.capture(), any());
        assertThat(keys.getAllValues().get(0)).isEqualTo(keys.getAllValues().get(1));
    }
}
