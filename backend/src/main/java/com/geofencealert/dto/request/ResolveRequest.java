package com.geofencealert.dto.request;

/** Body of POST /api/v1/alerts/{alertId}/resolve. The note (1 to 500 characters) is checked by the service. */
public record ResolveRequest(String note) {
}
