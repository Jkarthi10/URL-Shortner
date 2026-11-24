package com.urlshortener.safety;

public class SafetyCheckUnavailableException extends RuntimeException {

    public SafetyCheckUnavailableException(String message) {
        super(message);
    }
}
