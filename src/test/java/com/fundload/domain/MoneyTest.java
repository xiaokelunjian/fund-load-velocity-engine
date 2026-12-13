package com.fundload.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoneyTest {

    @Test
    void parsesDollarAmountsExactlyIntoCents() {
        assertEquals(12_345, Money.parseDollars("$123.45").cents());
        assertEquals(1_200, Money.parseDollars("$12").cents());
        assertEquals(1_230, Money.parseDollars("$12.3").cents());
        assertEquals(5, Money.parseDollars("$0.05").cents());
    }

    @Test
    void acceptsMaximumRepresentableCents() {
        assertEquals(Long.MAX_VALUE, Money.parseDollars("$92233720368547758.07").cents());
    }

    @Test
    void rejectsInvalidAmountSyntaxAndNegativeInput() {
        for (String value : new String[]{"", "$", "12.34", "$-1.00", "$1.234", "$1.", "$ 1.00", "$1,000.00", "$1e2"}) {
            assertThrows(IllegalArgumentException.class, () -> Money.parseDollars(value), value);
        }
    }

    @Test
    void rejectsAmountsOutsideLongCentsRange() {
        assertThrows(IllegalArgumentException.class,
                () -> Money.parseDollars("$92233720368547758.08"));
    }

    @Test
    void additionAndSubtractionAreExactAndDetectOverflow() {
        assertEquals(Money.ofCents(15), Money.ofCents(20).minus(Money.ofCents(5)));
        assertEquals(Money.ofCents(25), Money.ofCents(20).plus(Money.ofCents(5)));
        assertThrows(ArithmeticException.class,
                () -> Money.ofCents(Long.MAX_VALUE).plus(Money.ofCents(1)));
        assertThrows(ArithmeticException.class,
                () -> Money.ofCents(Long.MIN_VALUE).minus(Money.ofCents(1)));
    }

    @Test
    void supportsSignedInternalValuesAndFormatsThemWithoutOverflow() {
        assertTrue(Money.ofCents(-1).isNegative());
        assertEquals("-$92233720368547758.08", Money.ofCents(Long.MIN_VALUE).toString());
        assertEquals("$0.00", Money.zero().toString());
    }
}
