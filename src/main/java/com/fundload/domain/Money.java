package com.fundload.domain;

import java.math.BigInteger;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exact single-currency money represented as signed 64-bit minor units. */
public record Money(long cents) implements Comparable<Money> {

    private static final Pattern DOLLAR_AMOUNT = Pattern.compile("\\$([0-9]+)(?:\\.([0-9]{1,2}))?");
    private static final BigInteger ONE_HUNDRED = BigInteger.valueOf(100);
    private static final BigInteger MAX_CENTS = BigInteger.valueOf(Long.MAX_VALUE);

    public static Money zero() {
        return new Money(0);
    }

    public static Money ofCents(long cents) {
        return new Money(cents);
    }

    /** Parses the strict non-negative dollar input format without rounding. */
    public static Money parseDollars(String value) {
        Objects.requireNonNull(value, "value");
        Matcher matcher = DOLLAR_AMOUNT.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Amount must use the format $<digits>[.<one or two digits>]");
        }

        BigInteger dollars = new BigInteger(matcher.group(1));
        String fraction = matcher.group(2);
        BigInteger fractionalCents = fraction == null
                ? BigInteger.ZERO
                : new BigInteger(fraction.length() == 1 ? fraction + "0" : fraction);
        BigInteger totalCents = dollars.multiply(ONE_HUNDRED).add(fractionalCents);
        if (totalCents.compareTo(MAX_CENTS) > 0) {
            throw new IllegalArgumentException("Amount exceeds the supported cents range");
        }
        return new Money(totalCents.longValueExact());
    }

    public Money plus(Money other) {
        Objects.requireNonNull(other, "other");
        return new Money(Math.addExact(cents, other.cents));
    }

    public Money minus(Money other) {
        Objects.requireNonNull(other, "other");
        return new Money(Math.subtractExact(cents, other.cents));
    }

    public boolean isNegative() {
        return cents < 0;
    }

    public boolean isZero() {
        return cents == 0;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(cents, Objects.requireNonNull(other, "other").cents);
    }

    @Override
    public String toString() {
        BigInteger absoluteCents = BigInteger.valueOf(cents).abs();
        BigInteger[] parts = absoluteCents.divideAndRemainder(ONE_HUNDRED);
        int fractionalCents = parts[1].intValue();
        return (cents < 0 ? "-$" : "$") + parts[0] + "."
                + (fractionalCents < 10 ? "0" : "") + fractionalCents;
    }
}
