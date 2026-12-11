package com.geofencealert.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.database.entity.AssetPositionEntity;
import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.dto.response.LiveAlertResponse;
import com.geofencealert.dto.response.LiveAssetResponse;
import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.util.Paging;

/**
 * The state a console loads after (re)connecting to the stream: all positions and all active
 * alerts, paged. Loaded after the stream is open, so nothing falls between snapshot and stream;
 * overlaps are resolved on the client by version.
 */
@Service
public class LiveSnapshotService {

    public static final int DEFAULT_LIMIT = 1000;
    public static final int MAX_LIMIT = 5000;

    private final AssetPositionRepository positions;
    private final AlertRepository alerts;

    public LiveSnapshotService(AssetPositionRepository positions, AlertRepository alerts) {
        this.positions = positions;
        this.alerts = alerts;
    }

    @Transactional(readOnly = true)
    public PageResponse<LiveAssetResponse> assets(Integer limit, String cursor) {
        int size = Paging.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);
        List<AssetPositionEntity> rows = positions.findPageAfter(Paging.decodeTextCursor(cursor), size + 1);
        boolean more = rows.size() > size;
        List<AssetPositionEntity> page = more ? rows.subList(0, size) : rows;
        String next = more ? Paging.encodeTextCursor(page.get(page.size() - 1).assetId()) : null;
        return new PageResponse<>(page.stream().map(LiveAssetResponse::from).toList(), next);
    }

    @Transactional(readOnly = true)
    public PageResponse<LiveAlertResponse> activeAlerts(Integer limit, String cursor) {
        int size = Paging.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);
        List<AlertEntity> rows = alerts.findActivePage(Paging.decodeCursor(cursor), size + 1);
        boolean more = rows.size() > size;
        List<AlertEntity> page = more ? rows.subList(0, size) : rows;
        String next = more ? Paging.encodeCursor(page.get(page.size() - 1).id()) : null;
        return new PageResponse<>(page.stream().map(LiveAlertResponse::from).toList(), next);
    }
}
