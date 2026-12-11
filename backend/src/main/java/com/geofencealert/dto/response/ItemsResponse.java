package com.geofencealert.dto.response;

import java.util.List;

/** A bounded list without paging: {"items": [...]}. */
public record ItemsResponse<T>(List<T> items) {
}
