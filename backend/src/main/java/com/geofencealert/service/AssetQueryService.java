package com.geofencealert.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.AssetPositionEntity;
import com.geofencealert.database.entity.ReportEntity;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.database.repository.ReportRepository;
import com.geofencealert.domain.SourceType;
import com.geofencealert.dto.response.AssetPositionResponse;
import com.geofencealert.dto.response.BoundedListResponse;
import com.geofencealert.dto.response.TrackPointResponse;
import com.geofencealert.exception.ApiException;
import com.geofencealert.util.BoundingBox;
import com.geofencealert.util.Paging;

/** Current positions (map viewport, one asset) and tracks. */
@Service
public class AssetQueryService {

    public static final int DEFAULT_ASSET_LIMIT = 1000;
    public static final int MAX_ASSET_LIMIT = 5000;
    public static final int DEFAULT_TRACK_LIMIT = 500;
    public static final int MAX_TRACK_LIMIT = 5000;

    private final AssetPositionRepository positions;
    private final ReportRepository reports;

    public AssetQueryService(AssetPositionRepository positions, ReportRepository reports) {
        this.positions = positions;
        this.reports = reports;
    }

    /** Current positions inside the box, ordered by assetId; one extra row tells whether more matched. */
    @Transactional(readOnly = true)
    public BoundedListResponse<AssetPositionResponse> inBox(String bbox, Integer limit) {
        int size = Paging.limit(limit, DEFAULT_ASSET_LIMIT, MAX_ASSET_LIMIT);
        BoundingBox box = BoundingBox.parse(bbox);
        List<AssetPositionEntity> rows = positions.findInBoxes(box.envelopes(), size + 1);
        boolean truncated = rows.size() > size;
        List<AssetPositionEntity> page = truncated ? rows.subList(0, size) : rows;
        return new BoundedListResponse<>(page.stream().map(AssetPositionResponse::from).toList(), truncated);
    }

    @Transactional(readOnly = true)
    public AssetPositionResponse current(String assetId) {
        return positions.findById(assetId).map(AssetPositionResponse::from)
                .orElseThrow(() -> ApiException.notFound("No asset with this id"));
    }

    /**
     * Stored reports of one asset, oldest observedAt first, optionally within [from, to] and of
     * one source type (CR-1).
     */
    @Transactional(readOnly = true)
    public BoundedListResponse<TrackPointResponse> track(String assetId, String from, String to, String sourceType,
            Integer limit) {
        int size = Paging.limit(limit, DEFAULT_TRACK_LIMIT, MAX_TRACK_LIMIT);
        Instant fromInstant = parseInstant("from", from);
        Instant toInstant = parseInstant("to", to);
        if (fromInstant != null && toInstant != null && fromInstant.isAfter(toInstant)) {
            throw ApiException.validation("from must not be after to");
        }
        SourceType type = null;
        if (sourceType != null) {
            type = SourceType.parse(sourceType);
            if (type == null) {
                throw ApiException.validation("sourceType must be one of SATELLITE, GROUND, MOBILE, UNKNOWN");
            }
        }
        if (positions.findById(assetId).isEmpty()) {
            throw ApiException.notFound("No asset with this id");
        }
        List<ReportEntity> rows = reports.findTrack(assetId, fromInstant, toInstant, type, size + 1);
        boolean truncated = rows.size() > size;
        List<ReportEntity> page = truncated ? rows.subList(0, size) : rows;
        return new BoundedListResponse<>(page.stream().map(TrackPointResponse::from).toList(), truncated);
    }

    private static Instant parseInstant(String name, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            throw ApiException.validation(name + " must be an ISO-8601 instant, e.g. 2026-11-02T06:00:05.120Z");
        }
    }
}
