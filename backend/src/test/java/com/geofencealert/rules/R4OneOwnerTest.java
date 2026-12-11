package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R4 One owner: an alert has at most one owner. When several operators claim the same alert at
 * the same moment, exactly one succeeds.
 *
 * Breaks if: the claim is a read-then-write in application code, or the conditional
 * {@code WHERE status = 'OPEN'} is removed from the claim update (later claims then overwrite
 * the owner and also answer 200).
 */
@SuppressWarnings("rawtypes")
class R4OneOwnerTest extends PostgisTestBase {

    @RepeatedTest(3)
    void tenOperatorsClaimingAtOnceGiveExactlyOneOwner() throws Exception {
        String alertId = newOpenAlert();
        OPERATORS.forEach(this::tokenFor);   // sign in first, so the claims really start together

        List<Callable<ResponseEntity<Map>>> claims = new ArrayList<>();
        for (String operator : OPERATORS) {
            claims.add(() -> post("/api/v1/alerts/" + alertId + "/claim", operator, null));
        }
        List<ResponseEntity<Map>> results = runTogether(claims);

        List<ResponseEntity<Map>> won = results.stream().filter(r -> r.getStatusCode() == HttpStatus.OK).toList();
        List<ResponseEntity<Map>> lost = results.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT).toList();
        assertThat(won).hasSize(1);
        assertThat(lost).hasSize(OPERATORS.size() - 1);

        String owner = (String) won.get(0).getBody().get("claimedBy");
        assertThat(lost).allSatisfy(r -> assertThat(r.getBody())
                .containsEntry("code", "ALERT_ALREADY_CLAIMED")
                .containsEntry("claimedBy", owner));
        assertThat(jdbc.queryForObject("SELECT claimed_by FROM alert WHERE id = ?", String.class,
                Long.parseLong(alertId))).isEqualTo(owner);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM alert_audit WHERE alert_id = ? AND action = 'CLAIMED'", Integer.class,
                Long.parseLong(alertId))).as("exactly one CLAIMED audit entry").isEqualTo(1);
    }

    @Test
    void theOwnerClaimingAgainIs200WithoutChange() {
        String alertId = newOpenAlert();
        post("/api/v1/alerts/" + alertId + "/claim", OP1, null);
        ResponseEntity<Map> again = post("/api/v1/alerts/" + alertId + "/claim", OP1, null);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody()).containsEntry("claimedBy", OP1).containsEntry("status", "CLAIMED");
    }

    @Test
    void parallelClaimAndReleaseNeverLeaveTwoOwners() throws Exception {
        String alertId = newOpenAlert();
        post("/api/v1/alerts/" + alertId + "/claim", OP1, null);
        OPERATORS.forEach(this::tokenFor);
        List<Callable<ResponseEntity<Map>>> commands = new ArrayList<>();
        commands.add(() -> post("/api/v1/alerts/" + alertId + "/release", OP1, null));
        for (String operator : OPERATORS.subList(1, OPERATORS.size())) {
            commands.add(() -> post("/api/v1/alerts/" + alertId + "/claim", operator, null));
        }
        runTogether(commands);
        Map<String, Object> alert = jdbc.queryForMap("SELECT status, claimed_by FROM alert WHERE id = ?",
                Long.parseLong(alertId));
        if ("CLAIMED".equals(alert.get("status"))) {
            assertThat(alert.get("claimed_by")).isNotNull();
        }
        // At most one claim may have succeeded after the release.
        Integer claims = jdbc.queryForObject(
                "SELECT count(*) FROM alert_audit WHERE alert_id = ? AND action = 'CLAIMED'", Integer.class,
                Long.parseLong(alertId));
        assertThat(claims).isBetween(1, 2);
    }
}
