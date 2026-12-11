package com.geofencealert.dto.response;

import java.util.List;

import com.geofencealert.domain.RejectionCode;

/** Response of POST /api/v1/reports/batch (BatchResult in openapi.yaml). */
public record BatchResult(int received, int accepted, int duplicates, int rejected, List<Rejection> rejections) {

    public record Rejection(int line, RejectionCode code, String detail) {
    }
}
