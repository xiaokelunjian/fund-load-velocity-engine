package com.fundload.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadRequestTest {

    private static final Instant TIME = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void preservesIdentifiersAndAllowsZeroAsAValidNoOpRequest() {
        LoadRequest request = new LoadRequest("  id  ", "customer", Money.zero(), TIME);

        assertEquals("  id  ", request.id());
        assertTrue(request.isZeroAmount());
    }

    @Test
    void rejectsBlankIdentifiersAndNegativeAmounts() {
        assertThrows(IllegalArgumentException.class,
                () -> new LoadRequest(" ", "customer", Money.ofCents(1), TIME));
        assertThrows(IllegalArgumentException.class,
                () -> new LoadRequest("id", "\t", Money.ofCents(1), TIME));
        assertThrows(IllegalArgumentException.class,
                () -> new LoadRequest("id", "customer", Money.ofCents(-1), TIME));
    }

    @Test
    void distinguishesPositiveAmountFromNoOp() {
        assertFalse(new LoadRequest("id", "customer", Money.ofCents(1), TIME).isZeroAmount());
    }
}
