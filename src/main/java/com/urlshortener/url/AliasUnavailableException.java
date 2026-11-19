package com.urlshortener.url;

/** 409 Conflict: the requested custom alias is already taken or reserved. */
public class AliasUnavailableException extends RuntimeException {

    public AliasUnavailableException(String alias, String reason) {
        super("Alias '" + alias + "' is not available: " + reason);
    }
}
