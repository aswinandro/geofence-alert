package com.geofencealert.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import com.geofencealert.config.properties.IngestProperties;
import com.geofencealert.domain.ParsedLine;
import com.geofencealert.domain.Report;
import com.geofencealert.dto.response.BatchResult;
import com.geofencealert.exception.ApiException;
import com.geofencealert.exception.ErrorCode;
import com.geofencealert.filter.RequestIdFilter;

/**
 * Ingest of one request: split into lines, judge each line on its own (no database work),
 * then apply the valid ones in one transaction, retried if it loses a deadlock.
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final ReportParser parser;
    private final IngestTransaction transaction;
    private final IngestProperties properties;
    private final MeterRegistry metrics;
    private final Timer batchTimer;
    private final Counter conflictCounter;
    private final Counter retryCounter;

    public IngestService(ReportParser parser, IngestTransaction transaction, IngestProperties properties,
            MeterRegistry metrics) {
        this.parser = parser;
        this.transaction = transaction;
        this.properties = properties;
        this.metrics = metrics;
        this.batchTimer = Timer.builder("ingest.batch.duration").description("Time to process one batch")
                .register(metrics);
        this.conflictCounter = Counter.builder("ingest.duplicates.conflicting")
                .description("Duplicates whose content differs from the stored report").register(metrics);
        this.retryCounter = Counter.builder("ingest.batch.retries")
                .description("Batch transactions retried after a deadlock").register(metrics);
    }

    public BatchResult ingest(String body) {
        return batchTimer.record(() -> process(body));
    }

    private BatchResult process(String body) {
        List<String> lines = nonEmptyLines(body);
        if (lines.size() > properties.maxLines()) {
            throw new ApiException(ErrorCode.PAYLOAD_TOO_LARGE,
                    "A batch may contain at most " + properties.maxLines() + " non-empty lines");
        }

        // Every line is judged on its own; a bad line affects nothing else (R6).
        List<ParsedLine.Rejected> rejected = new ArrayList<>();
        Map<String, Report> firstByReportId = new LinkedHashMap<>();
        int repeatsInBatch = 0;
        List<String> conflicting = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            ParsedLine parsed = parser.parse(i + 1, lines.get(i));
            if (parsed instanceof ParsedLine.Rejected r) {
                rejected.add(r);
            } else if (parsed instanceof ParsedLine.Valid v) {
                Report earlier = firstByReportId.putIfAbsent(v.report().reportId(), v.report());
                if (earlier != null) {
                    repeatsInBatch++;   // the same report twice in one request: a duplicate
                    if (!earlier.equals(v.report())) {
                        conflicting.add(v.report().reportId());
                    }
                }
            }
        }
        List<Report> reports = new ArrayList<>(firstByReportId.values());

        IngestTransaction.Outcome outcome = applyWithRetry(reports, rejected, lines.size(), repeatsInBatch);
        conflicting.addAll(outcome.conflicting());

        metrics.counter("alerts.opened").increment(outcome.alertsOpened());
        int accepted = outcome.acceptedIds().size();
        int duplicates = reports.size() - accepted + repeatsInBatch;
        record(accepted, duplicates, rejected, conflicting);

        List<BatchResult.Rejection> rejections = rejected.stream()
                .map(r -> new BatchResult.Rejection(r.line(), r.code(), r.detail())).toList();
        return new BatchResult(lines.size(), accepted, duplicates, rejected.size(), rejections);
    }

    private IngestTransaction.Outcome applyWithRetry(List<Report> reports, List<ParsedLine.Rejected> rejected,
            int received, int repeatsInBatch) {
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.apply(reports, rejected, received, repeatsInBatch, requestId);
            } catch (PessimisticLockingFailureException e) {
                // Deadlock or lock failure (CannotAcquireLockException is a subclass). The whole
                // transaction rolled back, so running it again is safe.
                if (attempt >= properties.retryAttempts()) {
                    throw e;
                }
                retryCounter.increment();
                log.warn("Batch transaction lost a lock conflict, retrying (attempt {})", attempt + 1);
                sleepQuietly(10L * attempt);
            }
        }
    }

    private void record(int accepted, int duplicates, List<ParsedLine.Rejected> rejected, List<String> conflicting) {
        metrics.counter("ingest.lines", "outcome", "accepted").increment(accepted);
        metrics.counter("ingest.lines", "outcome", "duplicate").increment(duplicates);
        metrics.counter("ingest.lines", "outcome", "rejected").increment(rejected.size());
        for (ParsedLine.Rejected r : rejected) {
            metrics.counter("ingest.rejections", "code", r.code().name()).increment();
        }
        if (!conflicting.isEmpty()) {
            conflictCounter.increment(conflicting.size());
            // The rule says a duplicate changes nothing; this is logged so upstream can be told.
            log.warn("{} duplicate report(s) carried different content than the stored report; first reportId {}",
                    conflicting.size(), conflicting.get(0));
        }
    }

    /** Splits on \n (tolerating \r\n) and drops empty lines; line numbers count non-empty lines only. */
    static List<String> nonEmptyLines(String body) {
        List<String> lines = new ArrayList<>();
        for (String line : body.split("\n", -1)) {
            String trimmedEnd = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (!trimmedEnd.isBlank()) {
                lines.add(trimmedEnd);
            }
        }
        return lines;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
