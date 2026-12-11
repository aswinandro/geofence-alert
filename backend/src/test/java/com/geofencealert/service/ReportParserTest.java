package com.geofencealert.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.geofencealert.config.properties.IngestProperties;
import com.geofencealert.domain.ParsedLine;
import com.geofencealert.domain.RejectionCode;
import com.geofencealert.domain.Report;

/**
 * The validity table of the brief, line by line, including the problem lines found in the
 * supplied feed. Pure unit test: no database, no Spring.
 */
class ReportParserTest {

    private static final Instant NOW = Instant.parse("2026-11-02T07:00:00Z");
    private final ReportParser parser = new ReportParser(Clock.fixed(NOW, ZoneOffset.UTC),
            new IngestProperties(1000, 5_242_880, Duration.ofMinutes(5), 3));

    private static final String GOOD = """
            {"reportId":"3f9a1c2b7d4e5f60","assetId":"AST-00417","kind":"SURFACE","observedAt":"2026-11-02T06:00:05.120Z",\
            "lat":35.41267,"lon":170.88421,"speedKn":14.2,"headingDeg":271.4,"source":"SAT-2"}""";

    private ParsedLine parse(String raw) {
        return parser.parse(1, raw);
    }

    private RejectionCode codeOf(String raw) {
        ParsedLine parsed = parse(raw);
        assertThat(parsed).as("expected a rejection for %s", raw).isInstanceOf(ParsedLine.Rejected.class);
        return ((ParsedLine.Rejected) parsed).code();
    }

    private static String with(String field, String jsonValue) {
        return GOOD.replaceFirst("\"" + field + "\":(\"[^\"]*\"|[-0-9.]+)",
                java.util.regex.Matcher.quoteReplacement("\"" + field + "\":" + jsonValue));
    }

    private static String without(String field) {
        return GOOD.replaceFirst(",?\"" + field + "\":(\"[^\"]*\"|[-0-9.]+)", "").replace("{,", "{");
    }

    @Test
    void contractExampleIsValid() {
        ParsedLine parsed = parse(GOOD);
        assertThat(parsed).isInstanceOf(ParsedLine.Valid.class);
        Report r = ((ParsedLine.Valid) parsed).report();
        assertThat(r.reportId()).isEqualTo("3f9a1c2b7d4e5f60");
        assertThat(r.observedAt()).isEqualTo(Instant.parse("2026-11-02T06:00:05.120Z"));
        assertThat(r.lat()).isEqualTo(35.41267);
        assertThat(r.source()).isEqualTo("SAT-2");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"heartbeat\"",
            "{\"reportId\":\"a\",\"assetId\":\"AST-1\"",
            "[1,2,3]",
            "not json at all",
            "{\"reportId\":\"r1\"} {\"reportId\":\"r2\"}",
            "{\"lat\":1,\"lat\":2}"
    })
    void notOneJsonObjectIsMalformed(String raw) {
        assertThat(codeOf(raw)).isEqualTo(RejectionCode.MALFORMED_JSON);
    }

    @ParameterizedTest
    @CsvSource({ "reportId", "assetId", "observedAt", "lat", "lon" })
    void requiredFieldAbsentNullOrEmptyIsMissing(String field) {
        assertThat(codeOf(without(field))).isEqualTo(RejectionCode.MISSING_FIELD);
        assertThat(codeOf(with(field, "null"))).isEqualTo(RejectionCode.MISSING_FIELD);
        assertThat(codeOf(with(field, "\"\""))).isEqualTo(RejectionCode.MISSING_FIELD);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "lat|\"--\"", "lat|\"N/A\"", "lat|{}", "lat|[]", "lat|\"35.4\"", "lat|210", "lat|-90.0001",
            "lon|-761", "lon|180.5", "lon|true", "lat|1e999"
    })
    void badCoordinateIsInvalidCoordinate(String field, String value) {
        assertThat(codeOf(with(field, value))).isEqualTo(RejectionCode.INVALID_COORDINATE);
    }

    @Test
    void coordinateLimitsAndNullIslandAreValid() {
        assertThat(parse(with("lat", "90")).getClass()).isEqualTo(ParsedLine.Valid.class);
        assertThat(parse(with("lon", "-180")).getClass()).isEqualTo(ParsedLine.Valid.class);
        assertThat(parse(with("lat", "0").replace("170.88421", "0")).getClass()).isEqualTo(ParsedLine.Valid.class);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"2026-13-45T99:00:00Z\"", "\"yesterday\"", "\"2026-02-30T06:00:00Z\"",
            "\"2026-11-02T06:00:05\"", "\"2026-11-02\"", "1762063205120",
            "\"2031-01-01T00:00:00.000Z\""    // valid ISO but in the future: would freeze the position (R2)
    })
    void unreadableOrFutureTimestampIsInvalidTimestamp(String value) {
        assertThat(codeOf(with("observedAt", value))).isEqualTo(RejectionCode.INVALID_TIMESTAMP);
    }

    @Test
    void offsetTimestampIsAcceptedAndStoredAsUtc() {
        ParsedLine parsed = parse(with("observedAt", "\"2026-11-02T10:00:05.120+04:00\""));
        assertThat(((ParsedLine.Valid) parsed).report().observedAt()).isEqualTo(Instant.parse("2026-11-02T06:00:05.120Z"));
    }

    @Test
    void oldTimestampIsValidAndOnlyLate() {
        assertThat(parse(with("observedAt", "\"1970-01-01T00:00:00.000Z\""))).isInstanceOf(ParsedLine.Valid.class);
    }

    @Test
    void smallClockSkewIsAllowed() {
        assertThat(parse(with("observedAt", "\"2026-11-02T07:04:00Z\""))).isInstanceOf(ParsedLine.Valid.class);
        assertThat(codeOf(with("observedAt", "\"2026-11-02T07:06:00Z\""))).isEqualTo(RejectionCode.INVALID_TIMESTAMP);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"<script>alert(1)</script>\"", "\"AST-1'; DROP TABLE reports;--\"", "\"ast-00017\"",
            "\"AST-éè\"", "\"AB\"", "\"-AST-1\"", "17", "\"AST-0123456789012345678901234567890\""
    })
    void assetIdBreakingThePatternIsInvalidField(String value) {
        // Not uppercased: "ast-00017" and "AST-00017" would otherwise merge two identities.
        assertThat(codeOf(with("assetId", value))).isEqualTo(RejectionCode.INVALID_FIELD);
    }

    @Test
    void reportIdRules() {
        assertThat(parse(with("reportId", "\"" + "x".repeat(64) + "\""))).isInstanceOf(ParsedLine.Valid.class);
        assertThat(codeOf(with("reportId", "\"" + "x".repeat(65) + "\""))).isEqualTo(RejectionCode.INVALID_FIELD);
        assertThat(codeOf(with("reportId", "12345"))).isEqualTo(RejectionCode.INVALID_FIELD);
        assertThat(codeOf(with("reportId", "\"bad\\u0000id\""))).isEqualTo(RejectionCode.INVALID_FIELD);
    }

    @Test
    void optionalFieldsMayBeAbsentOrNull() {
        String minimal = "{\"reportId\":\"r1\",\"assetId\":\"AST-1\",\"observedAt\":\"2026-11-02T06:00:00Z\",\"lat\":1,\"lon\":2}";
        assertThat(parse(minimal)).isInstanceOf(ParsedLine.Valid.class);
        assertThat(parse(with("source", "null"))).isInstanceOf(ParsedLine.Valid.class);
    }

    @Test
    void optionalFieldOfTheWrongTypeIsInvalidField() {
        assertThat(codeOf(with("speedKn", "\"fast\""))).isEqualTo(RejectionCode.INVALID_FIELD);
        assertThat(codeOf(with("source", "42"))).isEqualTo(RejectionCode.INVALID_FIELD);
    }

    @Test
    void headingIsNormalisedAndUnknownFieldsAreIgnored() {
        Report r360 = ((ParsedLine.Valid) parse(with("headingDeg", "360.0"))).report();
        assertThat(r360.headingDeg()).isEqualTo(0.0);
        String extra = GOOD.replace("}", ",\"meta\":{\"x\":1},\"altM\":120}");
        assertThat(parse(extra)).isInstanceOf(ParsedLine.Valid.class);
    }

    @Test
    void firstBrokenRuleInCatalogueOrderIsReported() {
        // Missing lon and bad assetId: MISSING_FIELD comes first.
        assertThat(codeOf(with("assetId", "\"bad id\"").replace(",\"lon\":170.88421", ""))).isEqualTo(RejectionCode.MISSING_FIELD);
    }

    @Test
    void lineSplittingIgnoresEmptyLinesAndCarriageReturns() {
        assertThat(IngestService.nonEmptyLines("a\r\n\n  \nb\n")).containsExactly("a", "b");
    }
}
