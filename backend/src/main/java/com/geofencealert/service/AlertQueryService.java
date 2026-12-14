package com.geofencealert.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.database.repository.AlertAuditRepository;
import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.domain.AlertPosition;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.dto.response.AlertResponse;
import com.geofencealert.dto.response.AuditEntryResponse;
import com.geofencealert.dto.response.ItemsResponse;
import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.util.Paging;

/** Read side of alerts: bounded, cursor-paged lists, one alert, and its audit trail. */
@Service
public class AlertQueryService {

    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 500;
    /**
     * Upper bound of one audit trail response (the contract has no paging for it). An alert gets
     * one entry per command; reaching this would take hundreds of claim/release cycles.
     */
    public static final int MAX_AUDIT_ENTRIES = 1000;

    private final AlertRepository alerts;
    private final AlertAuditRepository audit;

    public AlertQueryService(AlertRepository alerts, AlertAuditRepository audit) {
        this.alerts = alerts;
        this.audit = audit;
    }

    /** Oldest first (openedAt, then id); the cursor is the last alert of the previous page. */
    @Transactional(readOnly = true)
    public PageResponse<AlertResponse> list(AlertStatus status, String assetId, String zoneId, Integer limit,
            String cursor) {
        int size = Paging.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);
        AlertPosition after = Paging.decodeAlertCursor(cursor);
        List<AlertEntity> rows = alerts.findPage(after, status, blankToNull(assetId), blankToNull(zoneId), size + 1);
        boolean more = rows.size() > size;
        List<AlertEntity> page = more ? rows.subList(0, size) : rows;
        AlertEntity last = page.isEmpty() ? null : page.get(page.size() - 1);
        String next = more ? Paging.encodeAlertCursor(last.openedAt(), last.id()) : null;
        return new PageResponse<>(page.stream().map(AlertResponse::from).toList(), next);
    }

    @Transactional(readOnly = true)
    public AlertResponse get(String alertId) {
        return alerts.findById(AlertIds.parse(alertId)).map(AlertResponse::from)
                .orElseThrow(() -> AlertIds.notFound(alertId));
    }

    @Transactional(readOnly = true)
    public ItemsResponse<AuditEntryResponse> auditTrail(String alertId) {
        long id = AlertIds.parse(alertId);
        if (alerts.findById(id).isEmpty()) {
            throw AlertIds.notFound(alertId);
        }
        return new ItemsResponse<>(audit.findByAlertId(id, MAX_AUDIT_ENTRIES).stream()
                .map(AuditEntryResponse::from).toList());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
