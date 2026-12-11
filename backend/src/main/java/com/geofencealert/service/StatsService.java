package com.geofencealert.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.IngestTotalsEntity;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.database.repository.IngestCounterRepository;
import com.geofencealert.dto.response.StatsResponse;

/** Running totals for GET /api/v1/stats, read from the database so both instances agree. */
@Service
public class StatsService {

    private final IngestCounterRepository counters;
    private final AssetPositionRepository positions;

    public StatsService(IngestCounterRepository counters, AssetPositionRepository positions) {
        this.counters = counters;
        this.positions = positions;
    }

    /** One repeatable-read transaction, so all the numbers come from the same snapshot. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StatsResponse current() {
        IngestTotalsEntity totals = counters.totals();
        long assets = positions.countWithPosition();
        // Alerts are introduced with the alert workflow; until then there are none.
        StatsResponse.AlertCounts alerts = new StatsResponse.AlertCounts(0, 0, 0);
        return new StatsResponse(totals.received(), totals.accepted(), totals.duplicates(), totals.rejected(),
                assets, alerts);
    }
}
