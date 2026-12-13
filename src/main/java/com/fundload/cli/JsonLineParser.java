package com.fundload.cli;

import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

final class JsonLineParser {

    private final JsonMapper mapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    LoadRequest parse(String line, long lineNumber) {
        if (line == null || line.isBlank()) {
            throw invalid(lineNumber, "blank lines are not valid JSON records");
        }

        JsonNode root;
        try {
            root = mapper.readTree(line);
        } catch (JacksonException malformed) {
            throw invalid(lineNumber, "malformed JSON object");
        }
        if (root == null || !root.isObject()) {
            throw invalid(lineNumber, "each line must contain one JSON object");
        }

        String id = requiredString(root, "id", lineNumber);
        String customerId = requiredString(root, "customer_id", lineNumber);
        String amountText = requiredString(root, "load_amount", lineNumber);
        String timeText = requiredString(root, "time", lineNumber);
        if (id.isBlank()) {
            throw invalid(lineNumber, "field 'id' must not be blank");
        }
        if (customerId.isBlank()) {
            throw invalid(lineNumber, "field 'customer_id' must not be blank");
        }

        Money amount;
        try {
            amount = Money.parseDollars(amountText);
        } catch (IllegalArgumentException invalidAmount) {
            throw invalid(lineNumber, "field 'load_amount' must be a non-negative dollar amount with at most two decimals");
        }

        OffsetDateTime timestamp;
        try {
            timestamp = OffsetDateTime.parse(timeText);
        } catch (DateTimeParseException invalidTime) {
            throw invalid(lineNumber, "field 'time' must be an ISO-8601 timestamp with an explicit UTC offset");
        }

        try {
            return new LoadRequest(id, customerId, amount, timestamp.toInstant());
        } catch (IllegalArgumentException invalidRequest) {
            throw invalid(lineNumber, "record contains an invalid identifier or amount");
        }
    }

    private static String requiredString(JsonNode root, String field, long lineNumber) {
        JsonNode value = root.get(field);
        if (value == null) {
            throw invalid(lineNumber, "missing required field '" + field + "'");
        }
        if (!value.isString()) {
            throw invalid(lineNumber, "field '" + field + "' must be a string");
        }
        return value.stringValue();
    }

    private static InputValidationException invalid(long lineNumber, String message) {
        return new InputValidationException(lineNumber, message);
    }
}
