package com.geofencealert.dto.response;

import java.util.List;

/** One page of a cursor-paged list. {@code nextCursor} is null on the last page. */
public record PageResponse<T>(List<T> items, String nextCursor) {
}
