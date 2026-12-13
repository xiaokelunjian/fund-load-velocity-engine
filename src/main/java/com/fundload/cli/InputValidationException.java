package com.fundload.cli;

public final class InputValidationException extends RuntimeException {

    private final long lineNumber;

    public InputValidationException(long lineNumber, String message) {
        super(message);
        this.lineNumber = lineNumber;
    }

    public long lineNumber() {
        return lineNumber;
    }
}
