package com.geofencealert.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.geofencealert.database.entity.AssetPositionEntity;
import com.geofencealert.database.entity.ReportEntity;
import com.geofencealert.database.repository.AlertRepository;
import com.geofencealert.database.repository.AssetPositionRepository;
import com.geofencealert.database.repository.IngestCounterRepository;
import com.geofencealert.database.repository.RejectedLineRepository;
import com.geofencealert.database.repository.ReportRepository;
import com.geofencealert.database.repository.ZoneRepository;
import com.geofencealert.domain.ParsedLine;
import com.geofencealert.domain.PositionUpdate;
import com.geofencealert.domain.Report;
import com.geofencealert.domain.ZoneEntry;

/**
 * The one database transaction of a batch. Everything here commits together or not at all,
 * so a retried batch (after a deadlock or a client re-send) can never half-apply.
 */
@Service
public class IngestTransaction {

    /**
     * @param acceptedIds  reportIds stored by this batch
     * @param conflicting  duplicates whose stored report has different content (same id, other data)
     * @param entries      restricted-zone entries caused by this batch, in event-time order per asset
     * @param alertsOpened alerts opened by those entries (an entry raises nothing while an alert
     *                     for that asset and zone is still OPEN or CLAIMED)
     */
    public record Outcome(Set<String> acceptedIds, List<String> conflicting, List<ZoneEntry> entries,
            int alertsOpened) {
    }

    private final ReportRepository reports;
    private final AssetPositionRepository positions;
    private final ZoneRepository zoneRepository;
    private final RejectedLineRepository rejectedLines;
    private final IngestCounterRepository counters;
    private final AlertRepository alerts;
    private final ZoneCatalog zones;

    public IngestTransaction(ReportRepository reports, AssetPositionRepository positions, ZoneRepository zoneRepository,
            RejectedLineRepository rejectedLines, IngestCounterRepository counters, AlertRepository alerts,
            ZoneCatalog zones) {
        this.reports = reports;
        this.positions = positions;
        this.zoneRepository = zoneRepository;
        this.rejectedLines = rejectedLines;
        this.counters = counters;
        this.alerts = alerts;
        this.zones = zones;
    }

    /**
     * @param valid          valid reports of the batch, at most one per reportId (first occurrence kept)
     * @param rejected       rejected lines of the batch
     * @param received       number of non-empty lines in the request
     * @param repeatsInBatch valid lines dropped because an earlier line of the same request had their reportId
     */
    @Transactional
    public Outcome apply(List<Report> valid, List<ParsedLine.Rejected> rejected, int received, int repeatsInBatch,
            String requestId) {
        rejectedLines.insertAll(rejected, requestId);

        // R1: only reports stored now go on; a duplicate changes nothing.
        Set<String> acceptedIds = reports.insertNew(valid);
        List<Report> accepted = valid.stream().filter(r -> acceptedIds.contains(r.reportId())).toList();
        List<String> conflicting = findConflictingDuplicates(valid, acceptedIds);

        List<ZoneEntry> entries = accepted.isEmpty() ? List.of() : moveCurrentPositions(accepted);

        // Alert rule: each entry into a restricted zone opens an alert, with its OPENED audit entry,
        // unless one is already OPEN or CLAIMED for that asset and zone (R3). Same transaction as the
        // position change, so a report never moves a position without raising its alert, or the reverse.
        int alertsOpened = alerts.openForEntries(firstEntryPerAssetAndZone(entries));

        counters.add(received, accepted.size(), valid.size() - accepted.size() + repeatsInBatch, rejected.size());
        return new Outcome(acceptedIds, conflicting, entries, alertsOpened);
    }

    /**
     * Within one batch an asset can enter the same zone twice (in, out, in). The first entry opens
     * the alert; the later one would only meet that alert while it is still open, so it is dropped.
     */
    private static List<ZoneEntry> firstEntryPerAssetAndZone(List<ZoneEntry> entries) {
        Map<String, ZoneEntry> first = new LinkedHashMap<>();
        for (ZoneEntry entry : entries) {
            first.putIfAbsent(entry.assetId() + "\u0000" + entry.zoneId(), entry);
        }
        return new ArrayList<>(first.values());
    }

    /**
     * R2: per asset, the accepted reports newer than the current position are applied in event-time
     * order, as if they had arrived one by one; older (late) reports stay in the track only.
     * Each step that moves the asset into a restricted zone it was not in is recorded as an entry.
     */
    private List<ZoneEntry> moveCurrentPositions(List<Report> accepted) {
        Map<String, List<Report>> byAsset = accepted.stream()
                .collect(Collectors.groupingBy(Report::assetId, LinkedHashMap::new, Collectors.toList()));
        Map<String, AssetPositionEntity> current = positions.lockForUpdate(new ArrayList<>(byAsset.keySet()));

        // Reports that move a position, in event-time order per asset.
        List<Report> moving = new ArrayList<>();
        for (Map.Entry<String, List<Report>> asset : byAsset.entrySet()) {
            AssetPositionEntity position = current.get(asset.getKey());
            asset.getValue().stream()
                    .filter(r -> r.isNewerThan(position.observedAt(), position.reportId()))
                    .sorted(eventTimeOrder())
                    .forEach(moving::add);
        }
        if (moving.isEmpty()) {
            return List.of();   // only late reports
        }

        List<List<String>> zonesOf = zoneRepository.findZoneIdsCovering(moving);
        List<ZoneEntry> entries = new ArrayList<>();
        Map<String, PositionUpdate> finalPositions = new LinkedHashMap<>();
        Map<String, Set<String>> inside = new LinkedHashMap<>();
        for (int i = 0; i < moving.size(); i++) {
            Report report = moving.get(i);
            List<String> now = zonesOf.get(i);
            Set<String> before = inside.computeIfAbsent(report.assetId(),
                    a -> new HashSet<>(current.get(a).zoneIds()));
            for (String zoneId : now) {
                if (!before.contains(zoneId) && zones.isRestricted(zoneId)) {
                    entries.add(new ZoneEntry(report.assetId(), zoneId, report));
                }
            }
            inside.put(report.assetId(), new HashSet<>(now));
            finalPositions.put(report.assetId(), new PositionUpdate(report, now));
        }
        positions.updateCurrentPositions(new ArrayList<>(finalPositions.values()));
        return entries;
    }

    private List<String> findConflictingDuplicates(List<Report> valid, Set<String> acceptedIds) {
        List<Report> duplicates = valid.stream().filter(r -> !acceptedIds.contains(r.reportId())).toList();
        if (duplicates.isEmpty()) {
            return List.of();
        }
        Map<String, ReportEntity> stored = reports.findByReportIds(duplicates.stream().map(Report::reportId).toList());
        List<String> conflicting = new ArrayList<>();
        for (Report duplicate : duplicates) {
            ReportEntity original = stored.get(duplicate.reportId());
            if (original != null && !sameContent(original, duplicate)) {
                conflicting.add(duplicate.reportId());
            }
        }
        return conflicting;
    }

    private static boolean sameContent(ReportEntity stored, Report report) {
        return Objects.equals(stored.assetId(), report.assetId())
                && Objects.equals(stored.observedAt(), report.observedAt())
                && stored.lat() == report.lat()
                && stored.lon() == report.lon();
    }

    static Comparator<Report> eventTimeOrder() {
        return Comparator.comparing(Report::observedAt).thenComparing(Report::reportId);
    }
}
