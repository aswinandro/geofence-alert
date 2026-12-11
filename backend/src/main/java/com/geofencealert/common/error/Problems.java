package com.geofencealert.common.error;

import java.net.URI;

import org.slf4j.MDC;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

import com.geofencealert.common.web.RequestIdFilter;

/** Builds RFC 9457 problem details in the one shape the whole API uses. */
public final class Problems {

    private Problems() {
    }

    public static ProblemDetail of(ErrorCode code, String detail, String path) {
        return of(code.status(), code, detail, path);
    }

    public static ProblemDetail of(HttpStatusCode status, ErrorCode code, String detail, String path) {
        ProblemDetail problem = ProblemDetail.forStatus(status);
        problem.setType(URI.create("about:blank"));
        problem.setTitle(code.title());
        problem.setDetail(detail);
        if (path != null) {
            problem.setInstance(URI.create(path));
        }
        problem.setProperty("code", code.name());
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (requestId != null) {
            problem.setProperty("requestId", requestId);
        }
        return problem;
    }
}
