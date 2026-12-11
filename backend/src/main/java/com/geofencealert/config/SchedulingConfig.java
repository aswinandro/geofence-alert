package com.geofencealert.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables the live-update poller and heartbeat (one of each per instance). */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
