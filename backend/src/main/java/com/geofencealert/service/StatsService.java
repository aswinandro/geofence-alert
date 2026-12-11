package com.geofencealert.service;

import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.IngestTotalsEntity;
import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.database.repository.IngestCounterRepository;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.dto.response.StatsResponse;

/** Running totals for GET /api/v1/stats, read from the database so both instances agree. */
@Service
public class StatsService {

    private final IngestCounterRepository counters;
    private final AssetPositionRepository positions;
    private final AlertRepository alerts;

    public StatsService(IngestCounterRepository counters, AssetPositionRepository positions, AlertRepository alerts) {
        this.counters = counters;
        this.positions = positions;
        this.alerts = alerts;
    }

    /** One repeatable-read transaction, so all the numbers come from the same snapshot. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StatsResponse current() {
        IngestTotalsEntity totals = counters.totals();
        long assets = positions.countWithPosition();
        Map<AlertStatus, Long> byStatus = alerts.countByStatus();
        StatsResponse.AlertCounts alertCounts = new StatsResponse.AlertCounts(byStatus.get(AlertStatus.OPEN),
                byStatus.get(AlertStatus.CLAIMED), byStatus.get(AlertStatus.RESOLVED));
        return new StatsResponse(totals.received(), totals.accepted(), totals.duplicates(), totals.rejected(),
                assets, alertCounts);
    }
}
