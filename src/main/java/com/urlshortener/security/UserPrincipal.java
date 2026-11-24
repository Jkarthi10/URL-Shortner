package com.urlshortener.security;

import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.util.Collection;
import java.util.List;

/**
 * The signed-in user as Spring Security sees it. It is stored (serialized) in the Redis-backed session,
 * so it holds only what requests need; the password hash is erased right after login.
 */
public final class UserPrincipal implements UserDetails, CredentialsContainer {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long id;
    private final String email;
    private final boolean admin;
    private String passwordHash;

    public UserPrincipal(long id, String email, String passwordHash, boolean admin) {
        this.id = id;
        this.email = email;
        this.passwordHash = passwordHash;
        this.admin = admin;
    }

    public long id() {
        return id;
    }

    public String email() {
        return email;
    }

    public boolean isAdmin() {
        return admin;
    }

    public Role role() {
        return admin ? Role.ADMIN : Role.USER;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return admin
                ? List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                : List.of(new SimpleGrantedAuthority("ROLE_USER"));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public void eraseCredentials() {
        this.passwordHash = null;
    }
}
