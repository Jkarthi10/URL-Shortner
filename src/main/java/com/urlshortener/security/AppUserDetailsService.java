package com.urlshortener.security;

import com.urlshortener.config.AuthProperties;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Locale;

/** Loads accounts for password login. Admin = ADMIN role in the database, or an email listed in config. */
@Service
public class AppUserDetailsService implements UserDetailsService {

    private final AppUserRepository users;
    private final AuthProperties authProperties;

    public AppUserDetailsService(AppUserRepository users, AuthProperties authProperties) {
        this.users = users;
        this.authProperties = authProperties;
    }

    @Override
    public UserPrincipal loadUserByUsername(String email) {
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        return users.findByEmail(normalized)
                .map(this::toPrincipal)
                .orElseThrow(() -> new UsernameNotFoundException("No account for that email"));
    }

    public UserPrincipal toPrincipal(AppUser user) {
        boolean admin = user.getRole() == Role.ADMIN || authProperties.isAdminEmail(user.getEmail());
        return new UserPrincipal(user.getId(), user.getEmail(), user.getPasswordHash(), admin);
    }
}
