package com.geofencealert.service;

import com.geofencealert.exception.ApiException;

/** alertId in the API is a string; internally it is the numeric row id. Anything else is not found. */
final class AlertIds {

    private AlertIds() {
    }

    static long parse(String alertId) {
        if (alertId == null || !alertId.matches("^[1-9][0-9]{0,17}$")) {
            throw notFound(alertId);
        }
        return Long.parseLong(alertId);
    }

    static ApiException notFound(String alertId) {
        return ApiException.notFound("No alert with this id");
    }
}
