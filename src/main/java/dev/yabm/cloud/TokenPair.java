package dev.yabm.cloud;

/**
 * Access/refresh token pair with absolute expiry.
 */
public record TokenPair(String accessToken, String refreshToken, long expiresAtEpochMillis) {
}
