package com.geofencealert.util;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import com.geofencealert.exception.ApiException;

/**
 * Shared rules for bounded, paged lists: limit checks and opaque cursors.
 * A cursor encodes the last id of the previous page; the next page starts after it.
 */
public final class Paging {

    private static final String PREFIX = "v1:";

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
}
