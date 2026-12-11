package com.geofencealert.service;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;

import com.geofencealert.config.properties.IngestProperties;
import com.geofencealert.domain.ParsedLine;
import com.geofencealert.domain.RejectionCode;
import com.geofencealert.domain.Report;

/**
 * Judges one line against the validity rules, with no database work (R6: a bad line cannot
 * block or corrupt anything). Checks run in the order of {@link RejectionCode}.
 */
@Component
public class ReportParser {

    static final Pattern ASSET_ID = Pattern.compile("^[A-Z0-9][A-Z0-9-]{2,31}$");
    static final int MAX_REPORT_ID = 64;
    static final int MAX_TEXT = 64;
    /** Earliest instant accepted; older values cannot be stored by PostgreSQL. */
    static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private static final List<String> REQUIRED = List.of("reportId", "assetId", "observedAt", "lat", "lon");

    /**
     * Strict reader: one JSON value per line (trailing content is an error) and no repeated keys,
     * because a line with two different "lat" values has no single meaning.
     */
    private final ObjectReader reader = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()
            .reader();

    private final Clock clock;
    private final IngestProperties properties;

    public ReportParser(Clock clock, IngestProperties properties) {
        this.clock = clock;
        this.properties = properties;
    }

    public ParsedLine parse(int line, String raw) {
        JsonNode node;
        try {
            node = reader.readTree(raw);
        } catch (IOException e) {
            return reject(line, RejectionCode.MALFORMED_JSON, "line is not valid JSON", raw);
        }
        if (node == null || !node.isObject()) {
            return reject(line, RejectionCode.MALFORMED_JSON, "line is not a JSON object", raw);
        }

        for (String field : REQUIRED) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull() || (value.isTextual() && value.asText().isBlank())) {
                return reject(line, RejectionCode.MISSING_FIELD, field + " is required", raw);
            }
        }

        JsonNode latNode = node.get("lat");
        JsonNode lonNode = node.get("lon");
        if (!latNode.isNumber() || !Double.isFinite(latNode.asDouble())
                || latNode.asDouble() < -90 || latNode.asDouble() > 90) {
            return reject(line, RejectionCode.INVALID_COORDINATE, "lat must be a number from -90 to 90", raw);
        }
        if (!lonNode.isNumber() || !Double.isFinite(lonNode.asDouble())
                || lonNode.asDouble() < -180 || lonNode.asDouble() > 180) {
            return reject(line, RejectionCode.INVALID_COORDINATE, "lon must be a number from -180 to 180", raw);
        }

        JsonNode observedNode = node.get("observedAt");
        if (!observedNode.isTextual()) {
            return reject(line, RejectionCode.INVALID_TIMESTAMP, "observedAt must be an ISO-8601 string", raw);
        }
        Instant observedAt;
        try {
            // Requires a date, a time and an offset (Z or +hh:mm); impossible dates are refused.
            observedAt = OffsetDateTime.parse(observedNode.asText(), DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    .toInstant()
                    .truncatedTo(ChronoUnit.MICROS);   // the precision PostgreSQL stores
        } catch (DateTimeParseException e) {
            return reject(line, RejectionCode.INVALID_TIMESTAMP, "observedAt is not an ISO-8601 instant", raw);
        }
        if (observedAt.isAfter(clock.instant().plus(properties.futureSkew()))) {
            return reject(line, RejectionCode.INVALID_TIMESTAMP, "observedAt is in the future", raw);
        }
        if (observedAt.isBefore(EARLIEST)) {
            return reject(line, RejectionCode.INVALID_TIMESTAMP, "observedAt is before year 1", raw);
        }

        JsonNode assetNode = node.get("assetId");
        if (!assetNode.isTextual() || !ASSET_ID.matcher(assetNode.asText()).matches()) {
            return reject(line, RejectionCode.INVALID_FIELD, "assetId must match ^[A-Z0-9][A-Z0-9-]{2,31}$", raw);
        }
        JsonNode reportNode = node.get("reportId");
        if (!reportNode.isTextual()) {
            return reject(line, RejectionCode.INVALID_FIELD, "reportId must be a string", raw);
        }
        String reportId = reportNode.asText();
        if (reportId.codePointCount(0, reportId.length()) > MAX_REPORT_ID) {
            return reject(line, RejectionCode.INVALID_FIELD, "reportId must have at most 64 characters", raw);
        }
        if (hasControlCharacter(reportId)) {
            return reject(line, RejectionCode.INVALID_FIELD, "reportId must not contain control characters", raw);
        }

        String kind;
        String source;
        Double speedKn;
        Double headingDeg;
        try {
            kind = optionalText(node, "kind");
            source = optionalText(node, "source");
            speedKn = optionalNumber(node, "speedKn");
            headingDeg = optionalNumber(node, "headingDeg");
        } catch (IllegalArgumentException e) {
            return reject(line, RejectionCode.INVALID_FIELD, e.getMessage(), raw);
        }
        if (headingDeg != null) {
            // A heading is an angle: 360 (and any other turn) is normalised to 0..360.
            headingDeg = ((headingDeg % 360) + 360) % 360;
        }

        return new ParsedLine.Valid(line, new Report(reportId, assetNode.asText(), observedAt,
                latNode.asDouble(), lonNode.asDouble(), kind, speedKn, headingDeg, source));
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        String text = value.asText();
        if (text.codePointCount(0, text.length()) > MAX_TEXT || hasControlCharacter(text)) {
            throw new IllegalArgumentException(field + " must be at most 64 printable characters");
        }
        return text;
    }

    private static Double optionalNumber(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        return value.asDouble();
    }

    /** Control characters (including NUL, which PostgreSQL text cannot hold) are never stored. */
    private static boolean hasControlCharacter(String text) {
        return text.chars().anyMatch(Character::isISOControl);
    }

    private static ParsedLine.Rejected reject(int line, RejectionCode code, String detail, String raw) {
        return new ParsedLine.Rejected(line, code, detail, raw);
    }
}
