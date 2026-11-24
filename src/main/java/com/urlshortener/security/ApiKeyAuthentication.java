package com.urlshortener.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;

import java.io.Serial;

/** A request authenticated with an API key rather than a browser session. */
public class ApiKeyAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private final UserPrincipal principal;

    public ApiKeyAuthentication(UserPrincipal principal) {
        super(principal.getAuthorities());
        this.principal = principal;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public UserPrincipal getPrincipal() {
        return principal;
    }
}
