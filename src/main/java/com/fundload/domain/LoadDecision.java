package com.fundload.domain;

import java.util.Objects;

public record LoadDecision(String id, String customerId, boolean accepted) {

    public LoadDecision {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(customerId, "customerId");
    }
}
