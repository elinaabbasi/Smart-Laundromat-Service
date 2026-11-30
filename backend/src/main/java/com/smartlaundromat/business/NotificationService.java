package com.smartlaundromat.business;

import java.util.List;

import com.smartlaundromat.model.Notification;
import com.smartlaundromat.dataaccess.NotificationRepository;

import org.springframework.stereotype.Service;

// Business rules for reading a customer's notifications.
@Service
public class NotificationService {
    private final NotificationRepository notifications;

    // Spring supplies what this class needs.
    public NotificationService(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    // The customer's 20 newest notifications.
    public List<Notification> recentForCustomer(String email) {
        return notifications.findRecentForCustomer(email, 20);
    }
}
