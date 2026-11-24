package com.urlshortener.security;

import com.urlshortener.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

    @Test
    void acceptsLongPassphrases() {
        assertThatNoException().isThrownBy(() -> AuthService.validatePassword("correct horse battery staple", "a@b.co"));
        assertThatNoException().isThrownBy(() -> AuthService.validatePassword("0123456789", "a@b.co"));
    }

    @Test
    void rejectsShortPasswords() {
        assertThatThrownBy(() -> AuthService.validatePassword("short", "a@b.co"))
                .isInstanceOf(ApiException.class).hasMessageContaining("at least 10");
    }

    @Test
    void rejectsPasswordsBcryptWouldTruncate() {
        // 25 three-byte characters = 75 bytes: over BCrypt's 72-byte limit, though only 25 characters long.
        assertThatThrownBy(() -> AuthService.validatePassword("€".repeat(25), "a@b.co"))
                .isInstanceOf(ApiException.class).hasMessageContaining("72 bytes");
    }

    @Test
    void rejectsTheEmailAsPassword() {
        assertThatThrownBy(() -> AuthService.validatePassword("someone@example.com", "someone@example.com"))
                .isInstanceOf(ApiException.class);
    }
}
