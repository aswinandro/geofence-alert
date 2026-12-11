package com.geofencealert.service;

import org.springframework.stereotype.Service;

import com.geofencealert.database.repository.DatabaseHealthRepository;

/** Readiness of this instance: it can serve requests only when it can reach the database. */
@Service
public class HealthService {

    private final DatabaseHealthRepository databaseHealth;

    public HealthService(DatabaseHealthRepository databaseHealth) {
        this.databaseHealth = databaseHealth;
    }

    public boolean isReady() {
        try {
            return databaseHealth.ping();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
