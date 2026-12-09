package com.smartlaundromat.business;

import com.smartlaundromat.dataaccess.NotificationRepository;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// UC6: listens for events and turns each one into a saved notification.
@Component
public class NotificationListener {
    private final NotificationRepository notifications;

    // Spring supplies what this class needs.
    public NotificationListener(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    // Runs when a reservation is confirmed.
    @EventListener
    public void onReservationConfirmed(ReservationConfirmed event) {
        notifications.save(event.customerId(), "Reservation confirmed: " + event.machineName()
                + " (reservation #" + event.reservationId() + ").");
    }

    // Runs when a reservation is cancelled.
    @EventListener
    public void onReservationCancelled(ReservationCancelled event) {
        String message = "Reservation cancelled: " + event.machineName()
                + " (reservation #" + event.reservationId() + ")"
                + switch (event.reason()) {
                    case MACHINE_DEACTIVATED -> " because the machine is no longer available.";
                    case ADMIN_REQUEST -> " by the laundromat.";
                    case CUSTOMER_REQUEST -> " at your request.";
                };
        if (event.refundedCents() > 0) {
            message += " Your payment of $%d.%02d %s has been refunded."
                    .formatted(event.refundedCents() / 100, event.refundedCents() % 100, event.currency());
        }
        notifications.save(event.customerId(), message);
    }
}