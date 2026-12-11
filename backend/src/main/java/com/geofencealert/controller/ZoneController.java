package com.geofencealert.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.geofencealert.service.ZoneService;

/** GET /api/v1/zones (added endpoint): the twelve zones as GeoJSON for the map. OPERATOR and SUPERVISOR. */
@RestController
public class ZoneController {

    private final ZoneService zones;

    public ZoneController(ZoneService zones) {
        this.zones = zones;
    }

    /** GeoJSON is JSON: a client asking for application/json gets the same document (geo+json preferred). */
    @GetMapping(path = "/api/v1/zones", produces = { "application/geo+json", "application/json" })
    public Map<String, Object> zones() {
        return zones.asGeoJson();
    }
}
