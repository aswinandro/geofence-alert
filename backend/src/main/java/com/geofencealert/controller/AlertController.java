package com.geofencealert.controller;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geofencealert.domain.AlertStatus;
import com.geofencealert.dto.request.ResolveRequest;
import com.geofencealert.dto.response.AlertResponse;
import com.geofencealert.dto.response.AuditEntryResponse;
import com.geofencealert.dto.response.ItemsResponse;
import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.security.Actor;
import com.geofencealert.service.AlertCommandService;
import com.geofencealert.service.AlertQueryService;

/** Alert endpoints of the fixed contract. OPERATOR and SUPERVISOR (see SecurityConfig). */
@RestController
@RequestMapping("/api/v1/alerts")
public class AlertController {

    private final AlertQueryService queries;
    private final AlertCommandService commands;

    public AlertController(AlertQueryService queries, AlertCommandService commands) {
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping
    public PageResponse<AlertResponse> list(@RequestParam(required = false) AlertStatus status,
            @RequestParam(required = false) String assetId,
            @RequestParam(required = false) String zoneId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return queries.list(status, assetId, zoneId, limit, cursor);
    }

    @GetMapping("/{alertId}")
    public AlertResponse get(@PathVariable String alertId) {
        return queries.get(alertId);
    }

    @GetMapping("/{alertId}/audit")
    public ItemsResponse<AuditEntryResponse> audit(@PathVariable String alertId) {
        return queries.auditTrail(alertId);
    }

    @PostMapping("/{alertId}/claim")
    public AlertResponse claim(@PathVariable String alertId, Authentication authentication) {
        return commands.claim(alertId, Actor.from(authentication));
    }

    @PostMapping("/{alertId}/release")
    public AlertResponse release(@PathVariable String alertId, Authentication authentication) {
        return commands.release(alertId, Actor.from(authentication));
    }

    @PostMapping("/{alertId}/resolve")
    public AlertResponse resolve(@PathVariable String alertId, @RequestBody ResolveRequest request,
            Authentication authentication) {
        return commands.resolve(alertId, request.note(), Actor.from(authentication));
    }
}
