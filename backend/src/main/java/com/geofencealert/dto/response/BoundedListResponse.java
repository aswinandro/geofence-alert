package com.geofencealert.dto.response;

import java.util.List;

/** A list cut at a limit: {@code truncated} is true when more items matched than were returned. */
public record BoundedListResponse<T>(List<T> items, boolean truncated) {
}
