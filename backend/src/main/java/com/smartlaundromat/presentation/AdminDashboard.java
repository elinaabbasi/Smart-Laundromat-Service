package com.smartlaundromat.presentation;

import java.security.Principal;

import com.smartlaundromat.business.AdminService;
import com.smartlaundromat.model.AdminDashboardView;
import com.smartlaundromat.model.AdminDashboardView.AdminCustomer;
import com.smartlaundromat.model.AdminDashboardView.Summary;
import com.smartlaundromat.model.Machine.Details;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// Admin-only API: dashboard, summary and machine management.
// SecurityConfig limits /api/admin to the ADMIN role.
@RestController
@RequestMapping("/api/admin")
public class AdminDashboard {
    private final AdminService admin;

    // Spring supplies what this class needs.
    public AdminDashboard(AdminService admin) {
        this.admin = admin;
    }

    // The dashboard: machines, reservations and payments.
    @GetMapping
    public AdminDashboardView dashboard(Principal account) {
        return admin.dashboard(account.getName());
    }

    // The summary counts.
    @GetMapping("/summary")
    public Summary summary() {
        return admin.summary();
    }

    // Adds a machine. Returns 201.
    @PostMapping("/machines")
    @ResponseStatus(HttpStatus.CREATED)
    public Details addMachine(@Valid @RequestBody MachineRequest request) {
        return admin.addMachine(request.name(), request.type(), request.status());
    }

    // Updates a machine's name, type and status.
    @PutMapping("/machines/{id}")
    public Details updateMachine(@PathVariable long id, @Valid @RequestBody MachineRequest request) {
        return admin.updateMachine(id, request.name(), request.type(), request.status());
    }

    // Deactivates a machine, then cancels and refunds its upcoming reservations.
    @PostMapping("/machines/{id}/deactivate")
    public Details deactivateMachine(@PathVariable long id) {
        return admin.deactivateMachine(id);
    }

    // Makes a machine bookable again.
    @PostMapping("/machines/{id}/reactivate")
    public Details reactivateMachine(@PathVariable long id) {
        return admin.reactivateMachine(id);
    }

    // Cancels a customer's upcoming reservation and refunds it. 404 if there is no such
    // reservation, 409 if it has started or is not confirmed, 502 if Stripe cannot refund (nothing changes).
    @PostMapping("/reservations/{id}/cancel")
    public AdminService.AdminReservationResult cancelReservation(@PathVariable long id) {
        return admin.cancelReservation(id);
    }

    // Disables a customer account: it can no longer sign in and its session ends.
    // 404 if there is no such customer (admin accounts cannot be disabled).
    @PostMapping("/customers/{id}/disable")
    public AdminCustomer disableCustomer(@PathVariable long id) {
        return admin.setCustomerActive(id, false);
    }

    // Lets a disabled customer sign in again.
    @PostMapping("/customers/{id}/enable")
    public AdminCustomer enableCustomer(@PathVariable long id) {
        return admin.setCustomerActive(id, true);
    }

    // The fields an admin sends for a machine. The annotations check them before the code runs.
    public record MachineRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Pattern(regexp = "WASHER|DRYER", message = "Choose WASHER or DRYER.") String type,
            @NotNull @Pattern(regexp = "AVAILABLE|RESERVED|IN_USE|OUT_OF_SERVICE",
                    message = "Choose AVAILABLE, RESERVED, IN_USE, or OUT_OF_SERVICE.") String status) {}
}
