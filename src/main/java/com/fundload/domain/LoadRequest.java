package com.fundload.domain;

import java.time.Instant;
import java.util.Objects;

public record LoadRequest(String id, String customerId, Money amount, Instant time) {

    public LoadRequest {
        requireNonBlank(id, "id");
        requireNonBlank(customerId, "customerId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(time, "time");
        if (amount.isNegative()) {
            throw new IllegalArgumentException("Load amount must not be negative");
        }
    }

    public boolean isZeroAmount() {
        return amount.isZero();
    }

    private static void requireNonBlank(String value, String fieldName) {
        Objects.requireNonNull(value, fieldName);
        if (value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
    }
}
