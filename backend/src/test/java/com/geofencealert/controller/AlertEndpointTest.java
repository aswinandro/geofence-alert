package com.geofencealert.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/** The alert endpoints of the contract: who may do what, every refusal code, reads and paging. */
@SuppressWarnings({ "rawtypes", "unchecked" })
class AlertEndpointTest extends PostgisTestBase {

    private ResponseEntity<Map> command(String alertId, String command, String user) {
        return post("/api/v1/alerts/" + alertId + "/" + command, user, null);
    }

    private ResponseEntity<Map> resolve(String alertId, String user, Object body) {
        return post("/api/v1/alerts/" + alertId + "/resolve", user, body);
    }

    private static void assertProblem(ResponseEntity<Map> r, HttpStatus status, String code) {
        assertThat(r.getStatusCode()).isEqualTo(status);
        assertThat(r.getBody()).containsEntry("code", code);
    }

    @Test
    void claimOpenAlertMakesTheCallerOwner() {
        String alertId = newOpenAlert();
        ResponseEntity<Map> r = command(alertId, "claim", OP1);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getBody()).containsEntry("status", "CLAIMED").containsEntry("claimedBy", OP1)
                .containsEntry("alertId", alertId);
        assertThat((String) r.getBody().get("claimedAt")).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z");
    }

    @Test
    void claimRefusals() {
        String alertId = newOpenAlert();
        command(alertId, "claim", OP1);
        assertProblem(command(alertId, "claim", OP2), HttpStatus.CONFLICT, "ALERT_ALREADY_CLAIMED");
        resolve(alertId, OP1, Map.of("note", "done"));
        assertProblem(command(alertId, "claim", OP2), HttpStatus.CONFLICT, "INVALID_STATE");
        assertProblem(command("999999999", "claim", OP1), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertProblem(command("not-a-number", "claim", OP1), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertProblem(command(alertId, "claim", FEED), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    void releaseByOwnerOrSupervisorOnly() {
        String alertId = newOpenAlert();
        assertProblem(command(alertId, "release", OP1), HttpStatus.CONFLICT, "INVALID_STATE");   // not claimed
        command(alertId, "claim", OP1);
        assertProblem(command(alertId, "release", OP2), HttpStatus.FORBIDDEN, "NOT_ALERT_OWNER");

        ResponseEntity<Map> bySupervisor = command(alertId, "release", SUPERVISOR);
        assertThat(bySupervisor.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(bySupervisor.getBody()).containsEntry("status", "OPEN").containsEntry("claimedBy", null);

        command(alertId, "claim", OP2);
        assertThat(command(alertId, "release", OP2).getBody()).containsEntry("status", "OPEN");
    }

    @Test
    void resolveRules() {
        String alertId = newOpenAlert();
        assertProblem(resolve(alertId, OP1, Map.of("note", "x")), HttpStatus.CONFLICT, "INVALID_STATE");   // open
        command(alertId, "claim", OP1);
        assertProblem(resolve(alertId, OP2, Map.of("note", "x")), HttpStatus.FORBIDDEN, "NOT_ALERT_OWNER");
        assertProblem(resolve(alertId, OP1, Map.of("note", "  ")), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(resolve(alertId, OP1, Map.of("note", "x".repeat(501))), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(resolve(alertId, OP1, Map.of()), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(resolve(alertId, OP1, null), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");

        ResponseEntity<Map> resolved = resolve(alertId, OP1, Map.of("note", "x".repeat(500)));
        assertThat(resolved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resolved.getBody()).containsEntry("status", "RESOLVED").containsEntry("resolvedBy", OP1);

        // Repeated by the same user: 200, unchanged (even with another note).
        ResponseEntity<Map> again = resolve(alertId, OP1, Map.of("note", "another note"));
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody()).containsEntry("resolutionNote", "x".repeat(500));
        // By somebody else: 409.
        assertProblem(resolve(alertId, SUPERVISOR, Map.of("note", "x")), HttpStatus.CONFLICT, "INVALID_STATE");
    }

    @Test
    void supervisorMayResolveAnAlertOwnedBySomebodyElse() {
        String alertId = newOpenAlert();
        command(alertId, "claim", OP1);
        ResponseEntity<Map> r = resolve(alertId, SUPERVISOR, Map.of("note", "closed by supervisor"));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getBody()).containsEntry("resolvedBy", SUPERVISOR).containsEntry("claimedBy", OP1);
    }

    @Test
    void oneAlertAndItsFields() {
        String alertId = newOpenAlert();
        Map body = get("/api/v1/alerts/" + alertId, OP1, Map.class).getBody();
        assertThat(body).containsKeys("alertId", "assetId", "zoneId", "status", "openedAt", "triggerReportId",
                "triggerObservedAt").containsEntry("zoneId", "Z-01").containsEntry("status", "OPEN");
        assertProblem(get("/api/v1/alerts/424242424", OP1, Map.class), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertProblem(get("/api/v1/alerts/424242424/audit", OP1, Map.class), HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    @Test
    void followingNextCursorReturnsEveryMatchingAlertExactlyOnce() {
        String asset = newAssetId();
        // Seven alerts for one asset: enter Z-01, resolve, leave, repeat.
        java.time.Instant t = java.time.Instant.now().minusSeconds(3600);
        Set<String> created = new HashSet<>();
        for (int i = 0; i < 7; i++) {
            report(asset, t.plusSeconds(2L * i), IN_Z01);
            String id = alertIds(asset).get(i).toString();
            created.add(id);
            command(id, "claim", OP1);
            resolve(id, OP1, Map.of("note", "ok"));
            report(asset, t.plusSeconds(2L * i + 1), OUTSIDE);
        }
        Set<String> seen = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            Map page = get("/api/v1/alerts?assetId=" + asset + "&limit=3" + (cursor == null ? "" : "&cursor=" + cursor),
                    OP1, Map.class).getBody();
            for (Map item : (List<Map>) page.get("items")) {
                assertThat(seen.add((String) item.get("alertId"))).as("no alert twice").isTrue();
            }
            cursor = (String) page.get("nextCursor");
            pages++;
        } while (cursor != null);
        assertThat(seen).isEqualTo(created);
        assertThat(pages).isEqualTo(3);
    }

    @Test
    void listIsInOpenedAtOrderEvenWhenIdsAreNot() {
        // Two batches running at once can take alert ids in one order and opening times in the other.
        String asset = newAssetId();
        java.time.Instant t = java.time.Instant.now().minusSeconds(3600);
        for (int i = 0; i < 3; i++) {
            report(asset, t.plusSeconds(2L * i), IN_Z01);
            String id = alertIds(asset).get(i).toString();
            command(id, "claim", OP1);
            resolve(id, OP1, Map.of("note", "ok"));
            report(asset, t.plusSeconds(2L * i + 1), OUTSIDE);
        }
        List<Long> ids = alertIds(asset);
        jdbc.update("UPDATE alert SET opened_at = opened_at + interval '1 hour' WHERE id = ?", ids.get(0));

        List<String> order = new java.util.ArrayList<>();
        List<String> openedAt = new java.util.ArrayList<>();
        String cursor = null;
        do {
            Map page = get("/api/v1/alerts?assetId=" + asset + "&limit=1" + (cursor == null ? "" : "&cursor=" + cursor),
                    OP1, Map.class).getBody();
            for (Map item : (List<Map>) page.get("items")) {
                order.add((String) item.get("alertId"));
                openedAt.add((String) item.get("openedAt"));
            }
            cursor = (String) page.get("nextCursor");
        } while (cursor != null);
        assertThat(order).containsExactly(ids.get(1).toString(), ids.get(2).toString(), ids.get(0).toString());
        assertThat(openedAt).isSorted();
    }

    @Test
    void listFiltersAndLimits() {
        String alertId = newOpenAlert();
        String asset = (String) get("/api/v1/alerts/" + alertId, OP1, Map.class).getBody().get("assetId");
        Map open = get("/api/v1/alerts?status=OPEN&assetId=" + asset + "&zoneId=Z-01", OP1, Map.class).getBody();
        assertThat((List<Map>) open.get("items")).extracting(i -> i.get("alertId")).containsExactly(alertId);
        Map claimed = get("/api/v1/alerts?status=CLAIMED&assetId=" + asset, OP1, Map.class).getBody();
        assertThat((List<Map>) claimed.get("items")).isEmpty();
        assertThat(claimed).containsEntry("nextCursor", null);

        assertProblem(get("/api/v1/alerts?status=SLEEPING", OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/alerts?limit=0", OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/alerts?limit=501", OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/alerts?cursor=garbage", OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
    }

    @Test
    void statsCountAlertsByStatus() {
        Map before = (Map) get("/api/v1/stats", OP1, Map.class).getBody().get("alerts");
        String alertId = newOpenAlert();
        command(alertId, "claim", OP1);
        newOpenAlert();
        Map after = (Map) get("/api/v1/stats", OP1, Map.class).getBody().get("alerts");
        assertThat(((Number) after.get("open")).longValue() - ((Number) before.get("open")).longValue()).isEqualTo(1);
        assertThat(((Number) after.get("claimed")).longValue() - ((Number) before.get("claimed")).longValue()).isEqualTo(1);
    }
}
