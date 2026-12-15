package com.closecircle.api.invitation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Invitation codes, e.g. {@code K7M2Q-9XH4T}: 10 characters, easy to read out or type. The database keeps only a
 * SHA-256 hash ({@code token_hash}, required and unique); the raw code exists only in the invitation email.
 * A code alone joins nobody: redeeming also needs a signed-in account with the invited email address, so 50 bits
 * are plenty and a leaked code is useless to anyone else.
 */
final class InvitationTokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    /** No 0/O/1/I/L: nothing to mix up when typing from an email. */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    static final int CODE_LENGTH = 10;

    private InvitationTokens() {
    }

    /** The raw code, 10 characters of {@link #ALPHABET}. */
    static String newToken() {
        var code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    /** What the person types or taps: upper case, no spaces or dashes ({@code k7m2q-9xh4t} is the same code). */
    static String normalize(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "").toUpperCase(java.util.Locale.ROOT);
    }

    /** {@code K7M2Q9XH4T} shown as {@code K7M2Q-9XH4T}. */
    static String display(String token) {
        return token.substring(0, CODE_LENGTH / 2) + "-" + token.substring(CODE_LENGTH / 2);
    }

    /**
     * A deterministic SHA-256 (no salt, unlike passwords) is used so the invitation can be found by its code;
     * the code is useless without the invited account, see the class comment. 
     */
    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }
}
