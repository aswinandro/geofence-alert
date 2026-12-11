package com.geofencealert;

import java.time.ZoneOffset;
import java.util.TimeZone;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class GeofenceAlertApplication {

    public static void main(String[] args) {
        // House convention: UTC everywhere, including log timestamps, whatever the host's zone is.
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC));
        SpringApplication.run(GeofenceAlertApplication.class, args);
    }
}
