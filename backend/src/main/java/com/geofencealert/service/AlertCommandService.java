package com.geofencealert.service;

import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.AlertEntity;
import com.geofencealert.database.repository.AlertAuditRepository;
import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.domain.AlertStatus;
import com.geofencealert.domain.AuditAction;
import com.geofencealert.dto.response.AlertResponse;
import com.geofencealert.exception.ApiException;
import com.geofencealert.exception.ErrorCode;
import com.geofencealert.security.Actor;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * The operator workflow: claim, release, resolve. Each command is one transaction in which the
 * state change and its audit entry are written together (R5); a repeated command that changes
 * nothing writes nothing.
 */
@Service
public class AlertCommandService {

    static final int MAX_NOTE = 500;
    /** A claim that finds the alert OPEN again after losing a race is retried this often. */
    private static final int CLAIM_ATTEMPTS = 3;

    private final AlertRepository alerts;
    private final AlertAuditRepository audit;
    private final MeterRegistry metrics;

    public AlertCommandService(AlertRepository alerts, AlertAuditRepository audit, MeterRegistry metrics) {
        this.alerts = alerts;
        this.audit = audit;
        this.metrics = metrics;
    }

    /**
     * OPEN -> CLAIMED; the caller becomes the owner. R4 rests on the conditional update in
     * {@link AlertRepository#claimIfOpen}: of several simultaneous claims exactly one updates the row.
     */
    @Transactional
    public AlertResponse claim(String alertId, Actor actor) {
        long id = AlertIds.parse(alertId);
        for (int attempt = 1; attempt <= CLAIM_ATTEMPTS; attempt++) {
            Optional<AlertEntity> claimed = alerts.claimIfOpen(id, actor.username());
            if (claimed.isPresent()) {
                audit.append(id, actor.username(), AuditAction.CLAIMED, AlertStatus.OPEN, AlertStatus.CLAIMED);
                metrics.counter("alerts.commands", "command", "claim", "outcome", "changed").increment();
                return AlertResponse.from(claimed.get());
            }
            AlertEntity current = alerts.findById(id).orElseThrow(() -> AlertIds.notFound(alertId));
            switch (current.status()) {
                case CLAIMED -> {
                    if (actor.username().equals(current.claimedBy())) {
                        return AlertResponse.from(current);   // repeated by the owner: no change
                    }
                    metrics.counter("alerts.commands", "command", "claim", "outcome", "lost_race").increment();
                    throw new ApiException(ErrorCode.ALERT_ALREADY_CLAIMED,
                            "This alert was claimed by " + current.claimedBy() + " first",
                            Map.of("claimedBy", current.claimedBy()));
                }
                case RESOLVED -> throw new ApiException(ErrorCode.INVALID_STATE, "This alert is already resolved");
                case OPEN -> {
                    // Claimed and released by others between our update and our read: try again.
                }
            }
        }
        throw new ApiException(ErrorCode.ALERT_ALREADY_CLAIMED, "This alert is being claimed by others; try again");
    }

    /** CLAIMED -> OPEN. Allowed for the owner and for a SUPERVISOR. */
    @Transactional
    public AlertResponse release(String alertId, Actor actor) {
        long id = AlertIds.parse(alertId);
        AlertEntity current = alerts.findByIdForUpdate(id).orElseThrow(() -> AlertIds.notFound(alertId));
        if (current.status() != AlertStatus.CLAIMED) {
            throw new ApiException(ErrorCode.INVALID_STATE, "Only a claimed alert can be released");
        }
        requireOwnerOrSupervisor(current, actor);
        AlertEntity released = alerts.markReleased(id);
        audit.append(id, actor.username(), AuditAction.RELEASED, AlertStatus.CLAIMED, AlertStatus.OPEN);
        metrics.counter("alerts.commands", "command", "release", "outcome", "changed").increment();
        return AlertResponse.from(released);
    }

    /** CLAIMED -> RESOLVED with a note of 1 to 500 characters. Allowed for the owner and for a SUPERVISOR. */
    @Transactional
    public AlertResponse resolve(String alertId, String note, Actor actor) {
        if (note == null || note.isBlank() || note.codePointCount(0, note.length()) > MAX_NOTE) {
            throw ApiException.validation("note must be 1 to " + MAX_NOTE + " characters and not blank");
        }
        long id = AlertIds.parse(alertId);
        AlertEntity current = alerts.findByIdForUpdate(id).orElseThrow(() -> AlertIds.notFound(alertId));
        switch (current.status()) {
            case RESOLVED -> {
                if (actor.username().equals(current.resolvedBy())) {
                    return AlertResponse.from(current);   // repeated by the same user: no change
                }
                throw new ApiException(ErrorCode.INVALID_STATE, "This alert was already resolved by "
                        + current.resolvedBy(), Map.of("resolvedBy", current.resolvedBy()));
            }
            case OPEN -> throw new ApiException(ErrorCode.INVALID_STATE, "Claim this alert before resolving it");
            case CLAIMED -> requireOwnerOrSupervisor(current, actor);
        }
        AlertEntity resolved = alerts.markResolved(id, actor.username(), note);
        audit.append(id, actor.username(), AuditAction.RESOLVED, AlertStatus.CLAIMED, AlertStatus.RESOLVED);
        metrics.counter("alerts.commands", "command", "resolve", "outcome", "changed").increment();
        return AlertResponse.from(resolved);
    }

    private static void requireOwnerOrSupervisor(AlertEntity alert, Actor actor) {
        if (!actor.username().equals(alert.claimedBy()) && !actor.isSupervisor()) {
            throw new ApiException(ErrorCode.NOT_ALERT_OWNER, "This alert is owned by " + alert.claimedBy(),
                    Map.of("claimedBy", alert.claimedBy()));
        }
    }
}
