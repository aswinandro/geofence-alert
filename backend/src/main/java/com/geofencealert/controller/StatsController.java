package com.geofencealert.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.geofencealert.dto.response.StatsResponse;
import com.geofencealert.service.StatsService;

/** GET /api/v1/stats, any authenticated role. */
@RestController
public class StatsController {

    private final StatsService statsService;

    public StatsController(StatsService statsService) {
        this.statsService = statsService;
    }

    @GetMapping("/api/v1/stats")
    public StatsResponse stats() {
        return statsService.current();
    }
}
