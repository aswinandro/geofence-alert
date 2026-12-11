package com.geofencealert.controller;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.geofencealert.dto.response.LiveAlertResponse;
import com.geofencealert.dto.response.LiveAssetResponse;
import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.service.LiveSnapshotService;
import com.geofencealert.service.LiveStreamService;

/**
 * Live updates for the console (added endpoints). A client opens the stream first, then loads the
 * snapshot pages; after any interruption it does both again. OPERATOR and SUPERVISOR.
 */
@RestController
@RequestMapping("/api/v1/live")
public class LiveController {

    private final LiveStreamService stream;
    private final LiveSnapshotService snapshot;

    public LiveController(LiveStreamService stream, LiveSnapshotService snapshot) {
        this.stream = stream;
        this.snapshot = snapshot;
    }

    /** Server-Sent Events: hello, assets, alerts, and keep-alive comments. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return stream.subscribe();
    }

    @GetMapping("/assets")
    public PageResponse<LiveAssetResponse> assets(@RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return snapshot.assets(limit, cursor);
    }

    @GetMapping("/alerts")
    public PageResponse<LiveAlertResponse> alerts(@RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return snapshot.activeAlerts(limit, cursor);
    }
}
