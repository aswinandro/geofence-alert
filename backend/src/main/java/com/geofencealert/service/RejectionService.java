package com.geofencealert.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.RejectedLineEntity;
import com.geofencealert.database.repository.RejectedLineRepository;
import com.geofencealert.dto.response.PageResponse;
import com.geofencealert.dto.response.RejectedLineResponse;
import com.geofencealert.util.Paging;

/** R6: rejected lines can be inspected later (what, why, when, which request), oldest first, paged. */
@Service
public class RejectionService {

    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 500;

    private final RejectedLineRepository rejectedLines;

    public RejectionService(RejectedLineRepository rejectedLines) {
        this.rejectedLines = rejectedLines;
    }

    @Transactional(readOnly = true)
    public PageResponse<RejectedLineResponse> list(Integer limit, String cursor) {
        int size = Paging.limit(limit, DEFAULT_LIMIT, MAX_LIMIT);
        long after = Paging.decodeCursor(cursor);
        // One extra row tells whether another page exists.
        List<RejectedLineEntity> rows = rejectedLines.findPage(after, size + 1);
        boolean more = rows.size() > size;
        List<RejectedLineEntity> page = more ? rows.subList(0, size) : rows;
        String next = more ? Paging.encodeCursor(page.get(page.size() - 1).id()) : null;
        return new PageResponse<>(page.stream().map(RejectionService::toResponse).toList(), next);
    }

    private static RejectedLineResponse toResponse(RejectedLineEntity e) {
        return new RejectedLineResponse(e.id(), e.receivedAt(), e.requestId(), e.lineNo(), e.code(), e.detail(),
                e.raw(), e.rawLength());
    }
}
