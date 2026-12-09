package com.smartlaundromat.business;

import java.time.ZoneOffset;
import java.util.List;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.dataaccess.AccountRepository;
import com.smartlaundromat.dataaccess.CartRepository;
import com.smartlaundromat.dataaccess.CartRepository.StoredItem;
import com.smartlaundromat.dataaccess.MachineRepository;
import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.model.Cart;
import com.smartlaundromat.model.Cart.Item;
import com.smartlaundromat.model.Cart.ItemRequest;
import com.smartlaundromat.model.Machine.Details;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Business rules for the shopping cart. The cart is saved in the database for the signed-in
// customer. Prices are never taken from the browser: they are worked out here every time.
@Service
public class CartService {
    // A cart can hold at most this many slots.
    static final int MAX_ITEMS = 10;

    private final AccountRepository accounts;
    private final CartRepository carts;
    private final MachineRepository machines;
    private final ReservationRepository reservations;

    public CartService(AccountRepository accounts, CartRepository carts, MachineRepository machines,
            ReservationRepository reservations) {
        this.accounts = accounts;
        this.carts = carts;
        this.machines = machines;
        this.reservations = reservations;
    }

    // The customer's cart with current prices, HST and total.
    @Transactional(readOnly = true)
    public Cart view(String email) {
        return price(carts.findItems(accounts.getId(email)));
    }

    // Adds one machine and time slot. Checks it the same way checkout will, so problems show up
    // early: valid times, a machine that can be booked, and a slot nobody has booked.
    // Adding exactly the same slot again changes nothing.
    @Transactional
    public Cart addItem(String email, ItemRequest request) {
        Prices.validateSlot(request.machineId(), request.startsAt(), request.endsAt());
        long customerId = accounts.lockForCheckout(email).id();
        long cartId = carts.lockCart(customerId);

        Details machine = machines.lockForCheckout(request.machineId())
                .orElseThrow(MachineService::machineNotFound);
        if (!machine.active() || !machine.status().equals("AVAILABLE")) {
            throw new ApplicationException(Reason.CONFLICT, "This machine is currently unavailable.");
        }
        var startsAt = request.startsAt().atOffset(ZoneOffset.UTC);
        var endsAt = request.endsAt().atOffset(ZoneOffset.UTC);
        if (reservations.isBooked(machine.id(), startsAt, endsAt)) {
            throw new ApplicationException(Reason.CONFLICT, "This machine is already booked for the selected time.");
        }

        if (!carts.hasExactItem(cartId, machine.id(), startsAt, endsAt)) {
            if (carts.overlapsItem(cartId, machine.id(), startsAt, endsAt)) {
                throw new ApplicationException(Reason.CONFLICT,
                        "This time overlaps a slot for the same machine that is already in your cart.");
            }
            if (carts.countItems(cartId) >= MAX_ITEMS) {
                throw new ApplicationException(Reason.CONFLICT,
                        "Your cart can hold up to " + MAX_ITEMS + " bookings. Check out or remove one first.");
            }
            carts.addItem(cartId, machine.id(), startsAt, endsAt);
        }
        return price(carts.findItems(customerId));
    }

    // Removes one item from the customer's own cart. 404 if it is not in their cart.
    @Transactional
    public Cart removeItem(String email, long itemId) {
        long customerId = accounts.lockForCheckout(email).id();
        if (!carts.removeItem(customerId, itemId)) {
            throw new ApplicationException(Reason.NOT_FOUND, "Cart item not found.");
        }
        return price(carts.findItems(customerId));
    }

    // Empties the customer's cart.
    @Transactional
    public void clear(String email) {
        carts.clear(accounts.lockForCheckout(email).id());
    }

    // Works out each item's price and the cart's subtotal, HST and total from the current rates.
    // Items that can no longer be booked are shown but not counted in the total.
    static Cart price(List<StoredItem> stored) {
        int subtotal = 0;
        int tax = 0;
        List<Item> items = new java.util.ArrayList<>();
        for (StoredItem item : stored) {
            int price = Prices.priceCents(item.machineType(),
                    Prices.blocks(item.startsAt().toInstant(), item.endsAt().toInstant()));
            items.add(new Item(item.id(), item.machineId(), item.machine(), item.machineType(),
                    item.startsAt(), item.endsAt(), price, item.available()));
            if (item.available()) {
                subtotal += price;
                tax += Prices.taxCents(price);
            }
        }
        return new Cart(items, subtotal, tax, subtotal + tax, Prices.PRICING.currency());
    }
}
