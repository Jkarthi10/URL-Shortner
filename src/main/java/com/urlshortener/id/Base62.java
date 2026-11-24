package com.urlshortener.id;

/**
 * Base62 encoding (0-9, a-z, A-Z) of non-negative longs.
 *
 * Base62 is URL-safe without escaping and denser than hex: a 64-bit Snowflake ID becomes at most
 * 11 characters (62^11 is greater than 2^63).
 */
public final class Base62 {

    static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final int BASE = ALPHABET.length();
    private static final int MAX_LENGTH = 11;

    private Base62() {
    }

    public static String encode(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("Base62 can only encode non-negative values: " + value);
        }
        if (value == 0) {
            return "0";
        }
        char[] buffer = new char[MAX_LENGTH];
        int pos = MAX_LENGTH;
        while (value > 0) {
            buffer[--pos] = ALPHABET.charAt((int) (value % BASE));
            value /= BASE;
        }
        return new String(buffer, pos, MAX_LENGTH - pos);
    }

    /** Left-pads with '0' to a fixed width, so every generated code has the same length. */
    public static String encode(long value, int width) {
        String encoded = encode(value);
        if (encoded.length() >= width) {
            return encoded;
        }
        return "0".repeat(width - encoded.length()) + encoded;
    }

    public static long decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Invalid Base62 string: " + encoded);
        }
        long result = 0;
        for (int i = 0; i < encoded.length(); i++) {
            int digit = indexOf(encoded.charAt(i));
            if (digit < 0) {
                throw new IllegalArgumentException("Invalid Base62 character '" + encoded.charAt(i) + "' in " + encoded);
            }
            try {
                result = Math.addExact(Math.multiplyExact(result, BASE), digit);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("Base62 value does not fit in a long: " + encoded);
            }
        }
        return result;
    }

    private static int indexOf(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'Z') {
            return c - 'A' + 36;
        }
        return -1;
    }
}
