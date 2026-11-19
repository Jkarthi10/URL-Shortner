package com.urlshortener.url;

/** 410 Gone: the link existed but has expired. */
public class ShortUrlExpiredException extends RuntimeException {

    public ShortUrlExpiredException(String shortCode) {
        super("Short URL '" + shortCode + "' has expired");
    }
}
