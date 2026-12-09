package com.smartlaundromat.presentation;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

import com.smartlaundromat.business.CartService;
import com.smartlaundromat.business.OrderService;
import com.smartlaundromat.model.Cart;
import com.smartlaundromat.model.Cart.CheckoutRequest;
import com.smartlaundromat.model.Cart.ItemRequest;
import com.smartlaundromat.model.Order;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Customer API for the shopping cart, checkout and orders (lecture 7).
// Only signed-in customers can use it (see SecurityConfig). Each customer only ever sees their own
// cart and orders, because the account always comes from the session, never from the request.
@RestController
public class CustomerCart {
    private final CartService carts;
    private final OrderService orders;

    // Spring supplies what this class needs.
    public CustomerCart(CartService carts, OrderService orders) {
        this.carts = carts;
        this.orders = orders;
    }

    // The cart with server-side prices, HST and total.
    @GetMapping("/api/cart")
    public Cart cart(Principal customer) {
        return carts.view(customer.getName());
    }

    // Adds a machine and time slot. Returns 201 with the updated cart.
    // 400 for bad times, 404 for an unknown machine, 409 if it cannot be booked.
    @PostMapping("/api/cart/items")
    @ResponseStatus(HttpStatus.CREATED)
    public Cart addItem(@RequestBody ItemRequest request, Principal customer) {
        return carts.addItem(customer.getName(), request);
    }

    // Removes one item. 404 if it is not in this customer's cart.
    @DeleteMapping("/api/cart/items/{id}")
    public Cart removeItem(@PathVariable long id, Principal customer) {
        return carts.removeItem(customer.getName(), id);
    }

    // Empties the cart. Returns 204.
    @DeleteMapping("/api/cart")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(Principal customer) {
        carts.clear(customer.getName());
    }

    // Checks out the cart: one order, one payment. 201 with the order, 402 if the card is declined,
    // 409 if an item can no longer be booked (nothing is charged), 502 if Stripe fails.
    @PostMapping("/api/cart/checkout")
    public ResponseEntity<?> checkout(@RequestBody CheckoutRequest request, Principal customer) {
        Optional<Order> order = orders.checkout(customer.getName(), request.testPaymentMethod());
        if (order.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.PAYMENT_REQUIRED, "Payment was declined. Try another payment method.");
            return ResponseEntity.of(problem).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(order.get());
    }

    // The customer's paid orders, newest first.
    @GetMapping("/api/orders")
    public List<Order> orders(Principal customer) {
        return orders.listForCustomer(customer.getName());
    }
}
