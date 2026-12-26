package com.apptracker.exception;

public class MonthlyLimitException extends RuntimeException {
    public MonthlyLimitException(String message) {
        super(message);
    }
}
