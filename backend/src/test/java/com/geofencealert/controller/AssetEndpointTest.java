package com.geofencealert.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import com.geofencealert.support.PostgisTestBase;

/**
 * Asset endpoints of the contract. Each test places its assets in its own empty area of the map,
 * so other tests' assets never fall inside the boxes queried here.
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
class AssetEndpointTest extends PostgisTestBase {

    private final Instant t0 = Instant.now().minusSeconds(3600);

    private List<String> idsIn(String bbox, String extra) {
        Map body = get("/api/v1/assets?bbox=" + bbox + extra, OP1, Map.class).getBody();
        return ((List<Map>) body.get("items")).stream().map(i -> (String) i.get("assetId")).toList();
    }

    private static void assertProblem(ResponseEntity<Map> r, HttpStatus status, String code) {
        assertThat(r.getStatusCode()).isEqualTo(status);
        assertThat(r.getBody()).containsEntry("code", code);
    }

    @Test
    void bboxReturnsCurrentPositionsInsideOrderedByAssetId() {
        String a = newAssetId();
        String b = newAssetId();
        String outside = newAssetId();
        report(a, t0, new double[] { -55.0, -115.0 });
        report(b, t0, new double[] { -55.5, -115.5 });
        report(outside, t0, new double[] { -50.0, -100.0 });
        // An asset that moved out of the box is no longer in it.
        String moved = newAssetId();
        report(moved, t0, new double[] { -55.2, -115.2 });
        report(moved, t0.plusSeconds(1), new double[] { -50.0, -100.0 });

        List<String> ids = idsIn("-116,-56,-114,-54", "");
        assertThat(ids).containsExactlyElementsOf(java.util.stream.Stream.of(a, b).sorted().toList());

        Map body = get("/api/v1/assets?bbox=-116,-56,-114,-54", OP1, Map.class).getBody();
        assertThat(body).containsEntry("truncated", false);
        Map item = ((List<Map>) body.get("items")).get(0);
        assertThat(item).containsKeys("assetId", "reportId", "observedAt", "lat", "lon", "source");
    }

    @Test
    void bboxAcrossThe180MeridianCoversBothSides() {
        String east = newAssetId();
        String west = newAssetId();
        String middle = newAssetId();
        report(east, t0, new double[] { -20.0, 179.9 });
        report(west, t0, new double[] { -20.0, -179.9 });
        report(middle, t0, new double[] { -20.0, 0.0 });
        List<String> ids = idsIn("179.5,-21,-179.5,-19", "");
        assertThat(ids).contains(east, west).doesNotContain(middle);
    }

    @Test
    void limitCutsTheListAndSaysSo() {
        for (int i = 0; i < 3; i++) {
            report(newAssetId(), t0, new double[] { -70.0 - i * 0.1, 60.0 });
        }
        Map body = get("/api/v1/assets?bbox=59,-71,61,-69&limit=2", OP1, Map.class).getBody();
        assertThat((List<Map>) body.get("items")).hasSize(2);
        assertThat(body).containsEntry("truncated", true);
    }

    @Test
    void invalidBboxOrLimitIs400() {
        for (String bad : List.of("1,2,3", "a,b,c,d", "0,95,1,96", "0,10,1,5", "-181,0,0,1", "0,0,1,1,2")) {
            assertProblem(get("/api/v1/assets?bbox=" + bad, OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        }
        assertProblem(get("/api/v1/assets", OP1, Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets?bbox=0,0,1,1&limit=5001", OP1, Map.class), HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets?bbox=0,0,1,1", FEED, Map.class), HttpStatus.FORBIDDEN, "FORBIDDEN");
    }

    @Test
    void oneAssetIsItsCurrentPosition() {
        String asset = newAssetId();
        String current = newReportId();
        postBatch(ndjson(List.of(line(current, asset, t0.plusSeconds(5)), line(newReportId(), asset, t0))));
        Map body = get("/api/v1/assets/" + asset, OP1, Map.class).getBody();
        assertThat(body).containsEntry("assetId", asset).containsEntry("reportId", current)
                .containsEntry("source", "SAT-1");
        assertProblem(get("/api/v1/assets/NO-SUCH-ASSET", OP1, Map.class), HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    @Test
    void trackIsOldestFirstIncludingLateReports() {
        String asset = newAssetId();
        String r1 = newReportId();
        String r2 = newReportId();
        String r3 = newReportId();
        postBatch(ndjson(List.of(line(r3, asset, t0.plusSeconds(30)))));
        postBatch(ndjson(List.of(line(r1, asset, t0))));               // late
        postBatch(ndjson(List.of(line(r2, asset, t0.plusSeconds(10)))));

        Map body = get("/api/v1/assets/" + asset + "/track", OP1, Map.class).getBody();
        assertThat((List<Map>) body.get("items")).extracting(i -> i.get("reportId")).containsExactly(r1, r2, r3);
        assertThat(body).containsEntry("truncated", false);

        Map window = get("/api/v1/assets/" + asset + "/track?from=" + t0.plusSeconds(5) + "&to=" + t0.plusSeconds(30),
                OP1, Map.class).getBody();
        assertThat((List<Map>) window.get("items")).extracting(i -> i.get("reportId")).containsExactly(r2, r3);

        Map limited = get("/api/v1/assets/" + asset + "/track?limit=2", OP1, Map.class).getBody();
        assertThat((List<Map>) limited.get("items")).extracting(i -> i.get("reportId")).containsExactly(r1, r2);
        assertThat(limited).containsEntry("truncated", true);
    }

    @Test
    void trackRefusals() {
        String asset = newAssetId();
        report(asset, t0, OUTSIDE);
        assertProblem(get("/api/v1/assets/NO-SUCH-ASSET/track", OP1, Map.class), HttpStatus.NOT_FOUND, "NOT_FOUND");
        assertProblem(get("/api/v1/assets/" + asset + "/track?from=yesterday", OP1, Map.class),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets/" + asset + "/track?from=" + t0.plusSeconds(10) + "&to=" + t0, OP1,
                Map.class), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets/" + asset + "/track?limit=0", OP1, Map.class), HttpStatus.BAD_REQUEST,
                "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets/" + asset + "/track?sourceType=satellite", OP1, Map.class),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertProblem(get("/api/v1/assets/" + asset + "/track?sourceType=", OP1, Map.class),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
    }

    /** A feed line with the given source ("null" in the JSON for null, absent for ABSENT). */
    private static String lineWithSource(String reportId, String assetId, Instant at, String source) {
        String sourceField = source == null ? ",\"source\":null"
                : "ABSENT".equals(source) ? "" : ",\"source\":\"" + source + "\"";
        return String.format(Locale.ROOT,
                "{\"reportId\":\"%s\",\"assetId\":\"%s\",\"observedAt\":\"%s\",\"lat\":10.0,\"lon\":10.0%s}",
                reportId, assetId, at, sourceField);
    }

    @Test
    void cr1EveryTrackPointHasItsSourceTypeAndTheTrackFiltersByIt() {
        String asset = newAssetId();
        List<String> sources = Arrays.asList("SAT-2", "GND-4", "MOB-1", "XYZ-9", null, "ABSENT", "sat-2");
        List<String> expected = List.of("SATELLITE", "GROUND", "MOBILE", "UNKNOWN", "UNKNOWN", "UNKNOWN", "UNKNOWN");
        List<String> lines = new java.util.ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            lines.add(lineWithSource(newReportId(), asset, t0.plusSeconds(i), sources.get(i)));
        }
        assertThat(intOf(postBatch(ndjson(lines)), "accepted")).isEqualTo(sources.size());

        List<Map> items = (List<Map>) get("/api/v1/assets/" + asset + "/track", OP1, Map.class).getBody().get("items");
        assertThat(items).extracting(i -> i.get("sourceType")).containsExactlyElementsOf(expected);
        // Stored, not only computed on the way out.
        assertThat(jdbc.queryForList("SELECT source_type FROM report WHERE asset_id = ? ORDER BY observed_at",
                String.class, asset)).containsExactlyElementsOf(expected);

        List<Map> unknown = (List<Map>) get("/api/v1/assets/" + asset + "/track?sourceType=UNKNOWN", OP1, Map.class)
                .getBody().get("items");
        assertThat(unknown).hasSize(4).allSatisfy(i -> assertThat(i.get("sourceType")).isEqualTo("UNKNOWN"));
        List<Map> ground = (List<Map>) get("/api/v1/assets/" + asset + "/track?sourceType=GROUND&from="
                + t0 + "&limit=1", OP1, Map.class).getBody().get("items");
        assertThat(ground).extracting(i -> i.get("source")).containsExactly("GND-4");
    }

    @Test
    void zonesAreServedAsGeoJsonWithTheMeridianZoneSplit() {
        Map body = get("/api/v1/zones", OP1, Map.class).getBody();
        List<Map> features = (List<Map>) body.get("features");
        assertThat(features).hasSize(12);
        Map z08 = features.stream().filter(f -> "Z-08".equals(f.get("id"))).findFirst().orElseThrow();
        assertThat((Map) z08.get("properties")).containsEntry("name", "Hotel Line").containsEntry("class", "RESTRICTED");
        Map geometry = (Map) z08.get("geometry");
        assertThat(geometry).containsEntry("type", "MultiPolygon");
        assertThat((List) geometry.get("coordinates")).hasSize(2);
    }

    @Test
    void zonesAreServedToAClientThatAsksForPlainJson() {
        // The console sends Accept: application/json; GeoJSON must not be refused with 406.
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokenFor(OP1));
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        ResponseEntity<Map> r = http.exchange("/api/v1/zones", HttpMethod.GET,
                new HttpEntity<>(headers), Map.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat((List) r.getBody().get("features")).hasSize(12);

        headers.setAccept(List.of(MediaType.valueOf("application/geo+json")));
        ResponseEntity<String> geo = http.exchange("/api/v1/zones", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(geo.getHeaders().getContentType().toString()).startsWith("application/geo+json");
    }
}
