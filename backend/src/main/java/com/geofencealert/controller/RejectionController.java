package com.geofencealert.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.dto.response.RejectedLineResponse;
import com.geofencealert.service.RejectionService;

/**
 * GET /api/v1/rejections (added endpoint, not part of the fixed contract): the stored rejected
 * lines, oldest first, with cursor paging. OPERATOR and SUPERVISOR.
 */
@RestController
public class RejectionController {

    private final RejectionService rejectionService;

    public RejectionController(RejectionService rejectionService) {
        this.rejectionService = rejectionService;
    }

    @GetMapping("/api/v1/rejections")
    public PageResponse<RejectedLineResponse> list(@RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return rejectionService.list(limit, cursor);
    }
}
