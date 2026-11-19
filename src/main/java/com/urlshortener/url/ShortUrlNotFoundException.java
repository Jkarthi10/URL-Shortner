package com.urlshortener.url;

/** 404 Not Found. */
public class ShortUrlNotFoundException extends RuntimeException {

    public ShortUrlNotFoundException(String shortCode) {
        super("No short URL exists for code '" + shortCode + "'");
    }
}
