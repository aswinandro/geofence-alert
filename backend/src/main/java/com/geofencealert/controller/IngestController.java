package com.geofencealert.controller;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

import com.geofencealert.config.properties.IngestProperties;
import com.geofencealert.dto.response.BatchResult;
import com.geofencealert.exception.ApiException;
import com.geofencealert.exception.ErrorCode;
import com.geofencealert.service.IngestService;

/**
 * POST /api/v1/reports/batch. Only application/x-ndjson is accepted (else 415, by the framework).
 * The body is read up to the size limit and handed to the service; no data access here.
 */
@RestController
@RequestMapping("/api/v1/reports")
public class IngestController {

    public static final String NDJSON = "application/x-ndjson";

    private final IngestService ingestService;
    private final IngestProperties properties;

    public IngestController(IngestService ingestService, IngestProperties properties) {
        this.ingestService = ingestService;
        this.properties = properties;
    }

    @PostMapping(path = "/batch", consumes = NDJSON)
    public BatchResult batch(HttpServletRequest request) throws IOException {
        return ingestService.ingest(readBody(request));
    }

    private String readBody(HttpServletRequest request) throws IOException {
        long limit = properties.maxBytes();
        if (request.getContentLengthLong() > limit) {
            throw tooLarge();
        }
        // Also enforced while reading, for chunked requests without a Content-Length.
        try (InputStream in = request.getInputStream()) {
            byte[] bytes = in.readNBytes((int) limit + 1);
            if (bytes.length > limit) {
                throw tooLarge();
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private ApiException tooLarge() {
        return new ApiException(ErrorCode.PAYLOAD_TOO_LARGE,
                "A batch may be at most " + properties.maxBytes() + " bytes");
    }
}
