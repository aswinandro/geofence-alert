package com.geofencealert.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.geofencealert.database.entity.ZoneEntity;
import com.geofencealert.database.repository.ZoneRepository;

/**
 * The zones' identity and class, read once at start-up. Zones are static reference data loaded
 * by migration, so this per-instance copy cannot diverge between instances.
 * Containment itself is always computed in PostGIS on the repaired geometry.
 */
@Service
public class ZoneCatalog {

    private final Map<String, ZoneEntity> zones;

    public ZoneCatalog(ZoneRepository zoneRepository) {
        Map<String, ZoneEntity> loaded = new LinkedHashMap<>();
        zoneRepository.findAll().forEach(z -> loaded.put(z.zoneId(), z));
        this.zones = java.util.Collections.unmodifiableMap(loaded);
    }

    public Optional<ZoneEntity> find(String zoneId) {
        return Optional.ofNullable(zones.get(zoneId));
    }

    public boolean isRestricted(String zoneId) {
        ZoneEntity zone = zones.get(zoneId);
        return zone != null && zone.isRestricted();
    }

    /** All zones, ordered by zoneId. */
    public List<ZoneEntity> all() {
        return List.copyOf(zones.values());
    }
}
