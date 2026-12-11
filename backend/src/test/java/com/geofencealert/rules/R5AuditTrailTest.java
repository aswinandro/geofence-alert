package com.geofencealert.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * R5 Audit trail: every change of the state of an alert is recorded in an append-only audit
 * trail, in the same transaction as the change. Both happen or neither.
 *
 * Breaks if: the audit insert is moved outside the command's transaction (e.g. REQUIRES_NEW, or
 * after commit), a no-op repeat writes an entry, or the append-only trigger is removed.
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
class R5AuditTrailTest extends PostgisTestBase {

    private List<Map> auditOf(String alertId) {
        return (List<Map>) get("/api/v1/alerts/" + alertId + "/audit", OP1, Map.class).getBody().get("items");
    }

    @Test
    void everyStateChangeHasExactlyOneEntryInOrder() {
        String alertId = newOpenAlert();
        String base = "/api/v1/alerts/" + alertId;
        post(base + "/claim", OP1, null);
        post(base + "/claim", OP1, null);                                   // repeat: no entry
        post(base + "/release", OP1, null);
        post(base + "/claim", OP2, null);
        post(base + "/resolve", OP2, Map.of("note", "Vessel left the area"));
        post(base + "/resolve", OP2, Map.of("note", "Vessel left the area")); // repeat: no entry

        List<Map> audit = auditOf(alertId);
        assertThat(audit).extracting(e -> e.get("action"))
                .containsExactly("OPENED", "CLAIMED", "RELEASED", "CLAIMED", "RESOLVED");
        assertThat(audit).extracting(e -> e.get("actor")).containsExactly("system", OP1, OP1, OP2, OP2);
        assertThat(audit).extracting(e -> e.get("fromStatus"))
                .containsExactly(null, "OPEN", "CLAIMED", "OPEN", "CLAIMED");
        assertThat(audit).extracting(e -> e.get("toStatus"))
                .containsExactly("OPEN", "CLAIMED", "OPEN", "CLAIMED", "RESOLVED");
    }

    @Test
    void refusedCommandsWriteNoEntry() {
        String alertId = newOpenAlert();
        String base = "/api/v1/alerts/" + alertId;
        post(base + "/release", OP1, null);                                   // 409: not claimed
        post(base + "/resolve", OP1, Map.of("note", "x"));                   // 409: open
        post(base + "/claim", OP1, null);
        post(base + "/release", OP2, null);                                   // 403: not owner
        assertThat(auditOf(alertId)).extracting(e -> e.get("action")).containsExactly("OPENED", "CLAIMED");
    }

    @Test
    void whenTheAuditInsertFailsTheStateChangeIsRolledBack() {
        String alertId = newOpenAlert();
        // Make every audit insert by op02 fail, as a disk or constraint failure would.
        jdbc.execute("""
                CREATE OR REPLACE FUNCTION test_fail_audit() RETURNS trigger AS $$
                BEGIN
                    IF NEW.actor = 'op02' THEN RAISE EXCEPTION 'simulated audit failure'; END IF;
                    RETURN NEW;
                END; $$ LANGUAGE plpgsql""");
        jdbc.execute("CREATE TRIGGER test_fail_audit BEFORE INSERT ON alert_audit FOR EACH ROW EXECUTE FUNCTION test_fail_audit()");
        try {
            ResponseEntity<Map> response = post("/api/v1/alerts/" + alertId + "/claim", OP2, null);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(response.getBody()).containsEntry("code", "INTERNAL_ERROR");
            assertThat(response.getBody().toString()).doesNotContain("simulated", "alert_audit");
        } finally {
            jdbc.execute("DROP TRIGGER test_fail_audit ON alert_audit");
            jdbc.execute("DROP FUNCTION test_fail_audit()");
        }
        // Neither happened: the alert is still OPEN with no owner, and there is no CLAIMED entry.
        Map<String, Object> alert = jdbc.queryForMap("SELECT status, claimed_by FROM alert WHERE id = ?",
                Long.parseLong(alertId));
        assertThat(alert).containsEntry("status", "OPEN").containsEntry("claimed_by", null);
        assertThat(auditOf(alertId)).extracting(e -> e.get("action")).containsExactly("OPENED");
    }

    @Test
    void theAuditTrailCannotBeChangedOrDeleted() {
        String alertId = newOpenAlert();
        long id = Long.parseLong(alertId);
        assertThatThrownBy(() -> jdbc.update("UPDATE alert_audit SET actor = 'someone' WHERE alert_id = ?", id))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM alert_audit WHERE alert_id = ?", id))
                .hasMessageContaining("append-only");
        assertThat(auditOf(alertId)).hasSize(1);
    }

    @Test
    void openingAnAlertWritesItsOpenedEntryInTheSameStatement() {
        String alertId = newOpenAlert();
        assertThat(auditOf(alertId)).singleElement().satisfies(e -> assertThat(e)
                .containsEntry("action", "OPENED").containsEntry("actor", "system").containsEntry("toStatus", "OPEN"));
    }
}
