package com.fundload.cli;

import com.fundload.domain.LoadRequest;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonLineParserTest {

    private final JsonLineParser parser = new JsonLineParser();

    @Test
    void parsesStringIdentifiersAndNormalizesAnExplicitOffsetToAnInstant() {
        LoadRequest request = parser.parse(
                "{\"id\":\"001\",\"customer_id\":\"c1\",\"load_amount\":\"$12.30\",\"time\":\"2024-01-01T02:00:00+02:00\"}",
                7);

        assertEquals("001", request.id());
        assertEquals("c1", request.customerId());
        assertEquals(1230, request.amount().cents());
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), request.time());
    }

    @Test
    void permitsUnknownPropertiesAndZeroAmounts() {
        LoadRequest request = parser.parse(
                "{\"id\":\"x\",\"customer_id\":\"c1\",\"load_amount\":\"$0\",\"time\":\"2024-01-01T00:00:00Z\",\"extra\":true}",
                1);
        assertEquals(0, request.amount().cents());
    }

    @Test
    void rejectsBlankMalformedNonObjectAndTrailingJson() {
        for (String line : new String[]{"", " ", "{bad}", "[]", "{} {}"}) {
            assertThrows(InputValidationException.class, () -> parser.parse(line, 2), line);
        }
    }

    @Test
    void rejectsDuplicateKeysMissingFieldsAndWrongTypes() {
        assertThrows(InputValidationException.class,
                () -> parser.parse("{\"id\":\"a\",\"id\":\"b\",\"customer_id\":\"c\",\"load_amount\":\"$1\",\"time\":\"2024-01-01T00:00:00Z\"}", 1));
        assertThrows(InputValidationException.class,
                () -> parser.parse("{\"id\":\"a\"}", 3));
        assertThrows(InputValidationException.class,
                () -> parser.parse("{\"id\":1,\"customer_id\":\"c\",\"load_amount\":\"$1\",\"time\":\"2024-01-01T00:00:00Z\"}", 4));
    }

    @Test
    void rejectsInvalidAmountsAndTimestampsWithLineContext() {
        InputValidationException amountError = assertThrows(InputValidationException.class,
                () -> parser.parse(json("$-1.00", "2024-01-01T00:00:00Z"), 11));
        assertEquals(11, amountError.lineNumber());
        assertThrows(InputValidationException.class,
                () -> parser.parse(json("$1.001", "2024-01-01T00:00:00Z"), 12));
        assertThrows(InputValidationException.class,
                () -> parser.parse(json("$1.00", "2024-01-01T00:00:00"), 13));
    }

    private static String json(String amount, String time) {
        return "{\"id\":\"a\",\"customer_id\":\"c\",\"load_amount\":\"" + amount
                + "\",\"time\":\"" + time + "\"}";
    }
}
