package com.geofencealert.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geofencealert.dto.response.AssetPositionResponse;
import com.geofencealert.dto.response.BoundedListResponse;
import com.geofencealert.dto.response.TrackPointResponse;
import com.geofencealert.service.AssetQueryService;

/** Asset endpoints of the fixed contract. OPERATOR and SUPERVISOR. */
@RestController
@RequestMapping("/api/v1/assets")
public class AssetController {

    private final AssetQueryService assets;

    public AssetController(AssetQueryService assets) {
        this.assets = assets;
    }

    /** Current positions inside the map viewport. */
    @GetMapping
    public BoundedListResponse<AssetPositionResponse> inBox(@RequestParam(required = false) String bbox,
            @RequestParam(required = false) Integer limit) {
        return assets.inBox(bbox, limit);
    }

    @GetMapping("/{assetId}")
    public AssetPositionResponse current(@PathVariable String assetId) {
        return assets.current(assetId);
    }

    @GetMapping("/{assetId}/track")
    public BoundedListResponse<TrackPointResponse> track(@PathVariable String assetId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String sourceType,
            @RequestParam(required = false) Integer limit) {
        return assets.track(assetId, from, to, sourceType, limit);
    }
}
