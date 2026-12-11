package com.geofencealert.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

class HealthEndpointTest extends PostgisTestBase {

    @Autowired
    TestRestTemplate http;

    @Test
    @SuppressWarnings("rawtypes") // the body is a plain JSON object; a raw Map is enough to read one field
    void healthIsUpWhenTheDatabaseIsReachable() {
        ResponseEntity<Map> response = http.getForEntity("/health", Map.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("status", "UP");
    }
}
