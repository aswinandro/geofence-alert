package com.geofencealert.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.geofencealert.database.entity.ZoneEntity;
import com.geofencealert.database.repository.ZoneRepository;

/**
 * The zones as a GeoJSON FeatureCollection for the map, built once (zones are static reference
 * data). Geometries are the repaired ones, so a zone across the 180 degree meridian arrives as a
 * MultiPolygon in two parts and draws correctly on both sides.
 */
@Service
public class ZoneService {

    private final ZoneRepository zoneRepository;
    private final ZoneCatalog catalog;
    private final ObjectMapper objectMapper;
    private volatile Map<String, Object> featureCollection;

    public ZoneService(ZoneRepository zoneRepository, ZoneCatalog catalog, ObjectMapper objectMapper) {
        this.zoneRepository = zoneRepository;
        this.catalog = catalog;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> asGeoJson() {
        Map<String, Object> result = featureCollection;
        if (result == null) {
            result = build();
            featureCollection = result;
        }
        return result;
    }

    private Map<String, Object> build() {
        List<Map<String, Object>> features = new ArrayList<>();
        for (String[] row : zoneRepository.findAllWithGeoJson()) {
            ZoneEntity zone = catalog.find(row[0]).orElseThrow();
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("zoneId", zone.zoneId());
            properties.put("name", zone.name());
            properties.put("class", zone.zoneClass().name());
            Map<String, Object> feature = new LinkedHashMap<>();
            feature.put("type", "Feature");
            feature.put("id", zone.zoneId());
            feature.put("properties", properties);
            feature.put("geometry", parse(row[1]));
            features.add(feature);
        }
        Map<String, Object> collection = new LinkedHashMap<>();
        collection.put("type", "FeatureCollection");
        collection.put("features", features);
        return collection;
    }

    private JsonNode parse(String geoJson) {
        try {
            return objectMapper.readTree(geoJson);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("PostGIS returned invalid GeoJSON", e);
        }
    }
}
