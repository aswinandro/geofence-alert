package com.geofencealert.util;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import com.geofencealert.domain.AlertPosition;
import com.geofencealert.exception.ApiException;

/**
 * Shared rules for bounded, paged lists: limit checks and opaque cursors.
 * A cursor encodes where the previous page ended (an id, a text key, or an alert's openedAt and id);
 * the next page starts after it.
 */
public final class Paging {

    private static final String PREFIX = "v1:";
    private static final String TEXT_PREFIX = "t1:";
    private static final String TIME_PREFIX = "a1:";

    private Paging() {
    }

    /** The contract: a limit outside 1..max is refused with 400 VALIDATION_FAILED. */
    public static int limit(Integer requested, int defaultLimit, int max) {
        if (requested == null) {
            return defaultLimit;
        }
        if (requested < 1 || requested > max) {
            throw ApiException.validation("limit must be between 1 and " + max);
        }
        return requested;
    }

    public static String encodeCursor(long lastId) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((PREFIX + lastId).getBytes(StandardCharsets.UTF_8));
    }

    /** A cursor that continues after a text key (e.g. an assetId). */
    public static String encodeTextCursor(String lastKey) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((TEXT_PREFIX + lastKey).getBytes(StandardCharsets.UTF_8));
    }

    /** The text key to continue after; "" when there is no cursor. */
    public static String decodeTextCursor(String cursor) {
        if (cursor == null || cursor.isEmpty()) {
            return "";
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.startsWith(TEXT_PREFIX)) {
                throw new IllegalArgumentException();
            }
            return decoded.substring(TEXT_PREFIX.length());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("cursor is not valid");
        }
    }

    /** The id to continue after; 0 when there is no cursor (start from the beginning). */
    public static long decodeCursor(String cursor) {
        if (cursor == null || cursor.isEmpty()) {
            return 0L;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.startsWith(PREFIX)) {
                throw new IllegalArgumentException();
            }
            long id = Long.parseLong(decoded.substring(PREFIX.length()));
            if (id < 0) {
                throw new IllegalArgumentException();
            }
            return id;
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("cursor is not valid");
        }
    }

    /** A cursor that continues after an alert, in (openedAt, id) order. */
    public static String encodeAlertCursor(Instant openedAt, long id) {
        long micros = Math.addExact(Math.multiplyExact(openedAt.getEpochSecond(), 1_000_000L), openedAt.getNano() / 1_000);
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((TIME_PREFIX + micros + ":" + id).getBytes(StandardCharsets.UTF_8));
    }

    /** The alert to continue after; null when there is no cursor (start from the beginning). */
    public static AlertPosition decodeAlertCursor(String cursor) {
        if (cursor == null || cursor.isEmpty()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (!decoded.startsWith(TIME_PREFIX)) {
                throw new IllegalArgumentException();
            }
            String[] parts = decoded.substring(TIME_PREFIX.length()).split(":", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            long id = Long.parseLong(parts[1]);
            if (id < 0) {
                throw new IllegalArgumentException();
            }
            return new AlertPosition(Long.parseLong(parts[0]), id);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("cursor is not valid");
        }
    }
}
