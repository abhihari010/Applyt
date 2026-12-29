package com.apptracker.exception;

/** The model gave no usable answer. Has no cause, because that could hold what the user wrote and get logged. */
public class ModelFailedException extends RuntimeException {
    public ModelFailedException(String message) {
        super(message);
    }
}
