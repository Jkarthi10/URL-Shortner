package com.urlshortener.url;

/** 400 Bad Request: the long URL or option combination is not acceptable. */
public class InvalidUrlRequestException extends RuntimeException {

    public InvalidUrlRequestException(String message) {
        super(message);
    }
}
