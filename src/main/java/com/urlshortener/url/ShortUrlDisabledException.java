package com.urlshortener.url;

/** 410 Gone: the link was disabled by an admin or by the safety scanner. */
public class ShortUrlDisabledException extends RuntimeException {

    public ShortUrlDisabledException(String shortCode) {
        super("Short URL '" + shortCode + "' has been disabled");
    }
}
