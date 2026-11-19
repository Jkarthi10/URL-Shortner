package com.urlshortener.url;

import org.springframework.http.HttpStatus;

/**
 * <ul>
 *   <li>{@link #PERMANENT} (301): browsers and proxies cache it, so repeat visits never reach the server.
 *       Faster for users and cheaper for us, but we lose click analytics and can never change or expire the link.</li>
 *   <li>{@link #TEMPORARY} (302): every click comes back to us. It is the default because it keeps analytics,
 *       expiry and edits possible.</li>
 * </ul>
 */
public enum RedirectType {
    PERMANENT(HttpStatus.MOVED_PERMANENTLY),
    TEMPORARY(HttpStatus.FOUND);

    private final HttpStatus status;

    RedirectType(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
