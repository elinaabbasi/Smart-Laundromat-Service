package com.smartlaundromat.model;

import java.time.OffsetDateTime;

// A message shown to a customer.
public record Notification(long id, String message, OffsetDateTime createdAt) {}
