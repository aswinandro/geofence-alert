package com.geofencealert.common.json;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

/**
 * House convention: every timestamp in the API is ISO-8601 UTC with exactly three digits of
 * milliseconds and a Z, e.g. 2026-11-02T06:00:05.120Z. Jackson's default drops trailing zeros
 * (".12Z") or prints microseconds, so instants get a fixed-width serializer.
 */
@Configuration
public class JsonConfig {

    public static final DateTimeFormatter API_INSTANT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    @Bean
    Jackson2ObjectMapperBuilderCustomizer instantMillisFormat() {
        return builder -> builder.serializerByType(Instant.class, new InstantMillisSerializer());
    }

    static final class InstantMillisSerializer extends StdSerializer<Instant> {
        InstantMillisSerializer() {
            super(Instant.class);
        }

        @Override
        public void serialize(Instant value, JsonGenerator gen, SerializerProvider provider) throws IOException {
            gen.writeString(API_INSTANT.format(value));
        }
    }
}
