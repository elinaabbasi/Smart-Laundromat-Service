package com.smartlaundromat.business;

import com.smartlaundromat.business.ApplicationException.Reason;
import com.smartlaundromat.model.AdminDashboardView;
import com.smartlaundromat.model.AdminDashboardView.AdminCustomer;
import com.smartlaundromat.model.AdminDashboardView.Summary;
import com.smartlaundromat.model.Machine.Details;
import com.smartlaundromat.dataaccess.AccountRepository;
import com.smartlaundromat.dataaccess.AdminRepository;
import com.smartlaundromat.dataaccess.MachineRepository;
import com.smartlaundromat.dataaccess.ReservationRepository;
import com.smartlaundromat.dataaccess.ReservationRepository.CancelledReservation;
import com.smartlaundromat.dataaccess.ReservationRepository.LockedReservation;
import com.smartlaundromat.model.Reservation.Status;
import com.smartlaundromat.dataaccess.ReservationRepository.PaidPayment;

import org.springframework.context.ApplicationEventPublisher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// Business rules for administrators: dashboard, summary and machine management.
@Service
public class AdminService {
    private static final Logger log = LoggerFactory.getLogger(AdminService.class);

    private final AccountRepository accounts;
    private final AdminRepository admin;
    private final MachineRepository machines;
    private final ReservationRepository reservations;
    private final ApplicationEventPublisher events;
    private final Refunds refunds;

    public AdminService(AccountRepository accounts, AdminRepository admin, MachineRepository machines,
            ReservationRepository reservations, ApplicationEventPublisher events, Refunds refunds) {
        this.accounts = accounts;
        this.admin = admin;
        this.machines = machines;
        this.reservations = reservations;
        this.events = events;
        this.refunds = refunds;
    }

    // Reads all dashboard data in one read-only transaction so the tables agree with each other.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminDashboardView dashboard(String email) {
        return new AdminDashboardView(
                accounts.getName(email), machines.findAllForAdmin(), admin.findReservations(), admin.findPayments(),
                admin.findCustomers());
    }

    // Counts of machines, reservations and completed payments.
    public Summary summary() {
        return admin.getSummary();
    }

    // Adds a machine. Machine names must be unique.
    public Details addMachine(String name, String type, String status) {
        try {
            Details added = machines.add(name.strip(), type, status);
            events.publishEvent(new MachinesChanged(added.id()));
            return added;
        // The machine name is UNIQUE in the database, so a duplicate name fails here.
        } catch (DuplicateKeyException exception) {
            throw duplicateMachineName();
        }
    }

    // Changes a machine's name, type or status.
    public Details updateMachine(long id, String name, String type, String status) {
        try {
            Details updated = machines.update(id, name.strip(), type, status)
                    .orElseThrow(MachineService::machineNotFound);
            events.publishEvent(new MachinesChanged(id));
            return updated;
        // Same check when a machine is renamed.
        } catch (DuplicateKeyException exception) {
            throw duplicateMachineName();
        }
    }

    // Deactivates a machine, cancels its upcoming reservations and refunds their payments.
    // This runs as one transaction, so it all happens or none of it does.
    @Transactional
    public Details deactivateMachine(long id) {
        Details machine = machines.setActive(id, false).orElseThrow(MachineService::machineNotFound);

        int cancelled = 0;
        int refunded = 0;
        for (CancelledReservation reservation : reservations.cancelUpcomingForMachine(id)) {
            int refundedCents = 0;
            String currency = null;

            // Only reservations that were paid for need a refund.
            PaidPayment paid = refunds.refundIfPaid(reservation.id());
            if (paid != null) {
                refunded++;
                refundedCents = paid.amountCents();
                currency = paid.currency();
            }

            // Announce the event. NotificationListener saves the notification.
            events.publishEvent(new ReservationCancelled(reservation.customerId(), reservation.id(),
                    reservation.machine(), refundedCents, currency, ReservationCancelled.Reason.MACHINE_DEACTIVATED));
            cancelled++;
        }

        log.info("Machine {} deactivated: {} reservation(s) cancelled, {} payment(s) refunded",
                id, cancelled, refunded);
        events.publishEvent(new MachinesChanged(id));
        return machine;
    }

    // Cancels one customer's upcoming reservation for them (for example, the customer phoned in),
    // refunds its share of the payment through Stripe and notifies the customer. Same rules as a
    // customer cancelling: only a confirmed reservation that has not started. One transaction:
    // if Stripe cannot refund, nothing changes.
    @Transactional
    public AdminReservationResult cancelReservation(long reservationId) {
        LockedReservation reservation = reservations.lockById(reservationId)
                .orElseThrow(() -> new ApplicationException(Reason.NOT_FOUND, "Reservation not found."));
        Status current = Status.fromLabel(reservation.status());
        if (!current.canMoveTo(Status.CANCELLED)) {
            throw new ApplicationException(Reason.CONFLICT,
                    "Only confirmed reservations can be cancelled. This one is " + current.label().toLowerCase() + ".");
        }
        if (!reservation.startsAt().toInstant().isAfter(java.time.Instant.now())) {
            throw new ApplicationException(Reason.CONFLICT,
                    "This reservation has already started, so it cannot be cancelled.");
        }

        reservations.changeStatus(reservation.id(), current, Status.CANCELLED);
        PaidPayment paid = refunds.refundIfPaid(reservation.id());
        int refundedCents = paid == null ? 0 : paid.amountCents();
        log.info("Reservation {} cancelled by an admin, {} cents refunded", reservation.id(), refundedCents);
        events.publishEvent(new ReservationCancelled(reservation.customerId(), reservation.id(),
                reservation.machine(), refundedCents, paid == null ? null : paid.currency(),
                ReservationCancelled.Reason.ADMIN_REQUEST));
        return new AdminReservationResult(reservation.id(), Status.CANCELLED.label(), refundedCents);
    }

    // What the admin sees after cancelling: the new status and how much was refunded.
    public record AdminReservationResult(long id, String status, int refundedCents) {}

    // Disables or re-enables a customer account. A disabled customer cannot sign in, and their
    // current session ends on its next request (SessionAccountCheck sees the change).
    // Their reservations are kept. Admin accounts cannot be disabled here.
    public AdminCustomer setCustomerActive(long id, boolean active) {
        AdminCustomer customer = accounts.setCustomerActive(id, active).orElseThrow(() ->
                new ApplicationException(Reason.NOT_FOUND, "Customer not found."));
        log.info("Customer {} {}", id, active ? "enabled" : "disabled");
        return customer;
    }

    // Makes a deactivated machine bookable again.
    public Details reactivateMachine(long id) {
        Details machine = machines.setActive(id, true).orElseThrow(MachineService::machineNotFound);
        events.publishEvent(new MachinesChanged(id));
        return machine;
    }

    // Same error whether a machine is added or renamed.
    private static ApplicationException duplicateMachineName() {
        return new ApplicationException(Reason.CONFLICT, "A machine already uses that name.");
    }
}
