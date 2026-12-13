package com.fundload.domain;

import java.time.Instant;
import java.util.Objects;

/** A half-open interval [startInclusive, endExclusive). */
public record VelocityWindow(Instant startInclusive, Instant endExclusive) {

    public VelocityWindow {
        Objects.requireNonNull(startInclusive, "startInclusive");
        Objects.requireNonNull(endExclusive, "endExclusive");
        if (!startInclusive.isBefore(endExclusive)) {
            throw new IllegalArgumentException("Window start must be before its end");
        }
    }

    public boolean contains(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return !instant.isBefore(startInclusive) && instant.isBefore(endExclusive);
    }
}
