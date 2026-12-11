package com.geofencealert.common.json;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.context.annotation.Import;

import com.fasterxml.jackson.databind.ObjectMapper;

/** House convention: ISO-8601 UTC, exactly three millisecond digits and Z. */
@JsonTest
@Import(JsonConfig.class)
class InstantFormatTest {

    @Autowired
    ObjectMapper mapper;

    @Test
    void instantsAlwaysHaveThreeMillisecondDigits() throws Exception {
        assertThat(mapper.writeValueAsString(Map.of("t", Instant.parse("2026-11-02T06:00:05.120Z"))))
                .isEqualTo("{\"t\":\"2026-11-02T06:00:05.120Z\"}");
        assertThat(mapper.writeValueAsString(Map.of("t", Instant.parse("2026-11-02T06:00:05Z"))))
                .isEqualTo("{\"t\":\"2026-11-02T06:00:05.000Z\"}");
        // Microseconds are truncated, not rounded or printed.
        assertThat(mapper.writeValueAsString(Map.of("t", Instant.parse("2026-11-02T06:00:05.123999Z"))))
                .isEqualTo("{\"t\":\"2026-11-02T06:00:05.123Z\"}");
    }
}
