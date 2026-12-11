package com.geofencealert.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;

import com.geofencealert.domain.SourceType;
import com.geofencealert.support.PostgisTestBase;

/**
 * CR-1 (docs/CR-1.md) as it runs at a site: each test gets its own database at the 1.0.0 schema,
 * then the steps are applied while 1.0.0 and 1.1.0 writers and a reader keep working. Step 1 is
 * the Flyway migration V6; steps 3 (backfill) and 4 (contract) and the rollback are the operator's psql scripts, run
 * with psql inside the database container exactly as INSTALL.md runs them.
 */
class Cr1MigrationTest extends PostgisTestBase {

    private static final String V1_0 = "1.0.0";
    private static final String V1_1 = "1.1.0";
    private static final String READER = "reader";

    private static final List<String> SOURCES = Arrays.asList(
            "SAT-1", "GND-7", "MOB-3", "XYZ-9", null, "", "sat-2", "SAT", "SATX", " GND-1", "MOBILE", "GN");

    @Test
    void theDatabaseRuleAndTheApplicationRuleAgree() {
        for (String source : SOURCES) {
            String inDatabase = jdbc.queryForObject("SELECT source_type_of(?::text)", String.class, source);
            assertThat(inDatabase).as("source %s", source).isEqualTo(SourceType.of(source).name());
        }
    }

    @Test
    void upgradeUnderLiveTrafficFailsNothingAndCanBeRolledBackAndRepeated() throws Exception {
        Db db = createDatabase("cr1_upgrade");
        migrate(db, "5");
        insertOldReports(db, 30_000);
        assertStatusRuns(db);

        try (Traffic traffic = new Traffic(db)) {
            traffic.start(V1_0, 3);
            traffic.start(READER, 1);
            traffic.awaitMoreWrites(300);

            // Step 1 (expand): the first 1.1.0 instance starts and Flyway applies V6.
            migrate(db, null);
            assertStatusRuns(db);
            assertThat(column(db)).isEqualTo("nullable");
            assertThat(checkValidated(db)).isFalse();
            // Exactly the rows stored before step 1 (old ones and 1.0.0 writes so far) lack a
            // source type; last_id, read under the ALTER's lock, is the highest of them.
            long before = db.jdbc.queryForObject(
                    "SELECT count(*) FROM report WHERE id <= (SELECT last_id FROM source_type_backfill)", Long.class);
            assertThat(before).isGreaterThan(30_000);
            assertThat(nulls(db)).isEqualTo(before);
            traffic.start(V1_1, 2);
            traffic.awaitMoreWrites(300);
            // Rows written after step 1, by 1.0.0 (trigger) or 1.1.0 (application), have one.
            assertThat(nulls(db)).isEqualTo(before);

            // Step 4 is refused before step 3.
            ExecResult early = psql(db, "cr1-contract.sql");
            assertThat(early.getExitCode()).isNotZero();
            assertThat(early.getStderr()).contains("the backfill has not finished");

            // Step 3 (backfill), in small batches so it overlaps with the writers.
            ExecResult backfill = psql(db, "cr1-backfill.sql", "-v", "batch_size=1000", "-v", "pause_ms=5");
            assertThat(backfill.getExitCode()).as(backfill.getStderr()).isZero();
            assertThat(backfill.getStderr()).contains("CR-1 backfill complete");
            assertThat(nulls(db)).isZero();
            traffic.awaitMoreWrites(300);

            // Step 4 (contract): VALIDATE scans, SET NOT NULL does not (the validated CHECK proves it).
            ExecResult contract = psql(db, "cr1-contract.sql");
            assertThat(contract.getExitCode()).as(contract.getStderr()).isZero();
            assertThat(contract.getStderr()).contains("sufficient to prove that it does not contain nulls");
            assertThat(column(db)).isEqualTo("not null");
            assertThat(checkValidated(db)).isTrue();
            assertThat(psql(db, "cr1-contract.sql").getExitCode()).as("the contract script can run again").isZero();
            traffic.awaitMoreWrites(300);

            // Every row carries the rule's value for its source, whoever wrote it and when.
            for (Map<String, Object> row : db.jdbc.queryForList("SELECT DISTINCT source, source_type FROM report")) {
                String source = (String) row.get("source");
                assertThat(row.get("source_type")).as("source %s", source).isEqualTo(SourceType.of(source).name());
            }

            // Rollback: refused while a 1.1.0 instance is connected; then run with 1.0.0 still writing.
            traffic.stop(V1_1);
            try (Connection stillThere = db.connect("geofence-alert-backend/1.1.0 backend-2")) {
                ExecResult refused = psql(db, "cr1-rollback.sql");
                assertThat(refused.getExitCode()).isNotZero();
                assertThat(refused.getStderr()).contains("a 1.1.0 backend is still connected");
            }
            ExecResult rollback = psql(db, "cr1-rollback.sql");
            assertThat(rollback.getExitCode()).as(rollback.getStderr()).isZero();
            assertThat(column(db)).isEqualTo("absent");
            assertStatusRuns(db);
            assertThat(db.jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version = '6'",
                    Integer.class)).isZero();
            traffic.awaitMoreWrites(300);

            // And the upgrade can start again.
            migrate(db, null);
            assertThat(column(db)).isEqualTo("nullable");
            traffic.start(V1_1, 1);
            traffic.awaitMoreWrites(300);

            traffic.stopAll();
            System.out.printf(Locale.ROOT, "CR-1 upgrade test: %d writes, %d reads, longest statement %d ms%n",
                    traffic.writes.get(), traffic.reads.get(), traffic.longestMillis());
            assertThat(traffic.failures).as("failed statements during the upgrade").isEmpty();
            // Lock waits are bounded by the 100 ms lock_timeout of each DDL attempt.
            assertThat(traffic.longestMillis()).isLessThan(2_000);
        }
    }

    @Test
    void aNewInstallationEndsInTheSameSchemaAsAnUpgradedOne() {
        Db fresh = createDatabase("cr1_fresh");
        migrate(fresh, null);
        assertThat(column(fresh)).isEqualTo("not null");
        assertThat(fresh.jdbc.queryForObject("SELECT finished_at IS NOT NULL FROM source_type_backfill",
                Boolean.class)).isTrue();

        Db upgraded = createDatabase("cr1_upgraded");
        migrate(upgraded, "5");
        insertOldReports(upgraded, 1_000);
        migrate(upgraded, null);
        assertThat(psql(upgraded, "cr1-backfill.sql").getExitCode()).isZero();
        assertThat(psql(upgraded, "cr1-contract.sql").getExitCode()).isZero();

        assertThat(schemaOf(upgraded)).isEqualTo(schemaOf(fresh));
    }

    @Test
    void theBackfillCanBeStoppedAndContinues() throws SQLException {
        Db db = createDatabase("cr1_resume");
        migrate(db, "5");
        insertOldReports(db, 5_000);
        migrate(db, null);

        // The procedure commits each batch; cancelling it mid-way keeps the committed batches.
        // A statement timeout cancels it the same way an operator does (Ctrl-C, pg_cancel_backend).
        try (Connection con = db.connect(null); Statement st = con.createStatement()) {
            st.execute("SET statement_timeout = '300ms'");
            st.execute("CALL backfill_report_source_type(100, '50 milliseconds')");
            throw new AssertionError("the backfill should have been cancelled");
        } catch (SQLException expected) {
            assertThat(expected.getSQLState()).isEqualTo("57014"); // query_canceled
        }
        long left = nulls(db);
        assertThat(left).isBetween(1L, 4_999L);

        ExecResult resumed = psql(db, "cr1-backfill.sql");
        assertThat(resumed.getExitCode()).as(resumed.getStderr()).isZero();
        assertThat(nulls(db)).isZero();
        assertThat(db.jdbc.queryForObject("SELECT rows_set FROM source_type_backfill", Long.class)).isEqualTo(5_000L);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private record Db(String name, String url, JdbcTemplate jdbc) {

        Connection connect(String applicationName) throws SQLException {
            Properties props = new Properties();
            props.setProperty("user", postgis().getUsername());
            props.setProperty("password", postgis().getPassword());
            if (applicationName != null) {
                props.setProperty("ApplicationName", applicationName);
            }
            return DriverManager.getConnection(url, props);
        }
    }

    private Db createDatabase(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.execute("CREATE DATABASE " + name);
        String url = "jdbc:postgresql://" + postgis().getHost() + ":" + postgis().getMappedPort(5432) + "/" + name;
        DriverManagerDataSource ds = new DriverManagerDataSource(url, postgis().getUsername(), postgis().getPassword());
        return new Db(name, url, new JdbcTemplate(ds));
    }

    /** Flyway as the application runs it; target null means every migration. */
    private static void migrate(Db db, String target) {
        Flyway.configure()
                .dataSource(db.url, postgis().getUsername(), postgis().getPassword())
                .locations("classpath:db/migration")
                .target(target == null ? "latest" : target)
                .load()
                .migrate();
    }

    /** Reports as 1.0.0 stored them, before CR-1. */
    private static void insertOldReports(Db db, int count) {
        db.jdbc.update("""
                INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source)
                SELECT 'old-' || g, 'CR1-' || (g % 50), now() - g * interval '1 second', 10, 10,
                       (ARRAY['SAT-1', 'GND-7', 'MOB-3', 'XYZ-9', NULL, 'sat-2'])[1 + g % 6]
                FROM generate_series(1, ?) g
                """, count);
    }

    /** Runs one operator script with psql inside the database container. */
    private static ExecResult psql(Db db, String script, String... vars) {
        try {
            postgis().copyFileToContainer(MountableFile.forClasspathResource("db/operations/" + script),
                    "/tmp/" + script);
            List<String> command = new ArrayList<>(List.of("psql", "-X", "-U", postgis().getUsername(), "-d", db.name));
            command.addAll(List.of(vars));
            command.addAll(List.of("-f", "/tmp/" + script));
            return postgis().execInContainer(command.toArray(String[]::new));
        } catch (Exception e) {
            throw new IllegalStateException("psql " + script + " failed to run", e);
        }
    }

    /** cr1-status.sql works at every step, also before step 1 and after a rollback. */
    private static void assertStatusRuns(Db db) {
        ExecResult status = psql(db, "cr1-status.sql");
        assertThat(status.getExitCode()).isZero();
        assertThat(status.getStderr()).as(status.getStderr()).doesNotContain("ERROR");
    }

    private static String column(Db db) {
        List<Boolean> notNull = db.jdbc.queryForList("""
                SELECT attnotnull FROM pg_attribute
                WHERE attrelid = 'report'::regclass AND attname = 'source_type' AND NOT attisdropped
                """, Boolean.class);
        return notNull.isEmpty() ? "absent" : notNull.get(0) ? "not null" : "nullable";
    }

    private static boolean checkValidated(Db db) {
        return Boolean.TRUE.equals(db.jdbc.queryForObject(
                "SELECT convalidated FROM pg_constraint WHERE conname = 'report_source_type_check'", Boolean.class));
    }

    private static long nulls(Db db) {
        Long n = db.jdbc.queryForObject("SELECT count(*) FROM report WHERE source_type IS NULL", Long.class);
        return n == null ? 0 : n;
    }

    /** Columns, constraints, triggers and indexes of report, as comparable text. */
    private static List<String> schemaOf(Db db) {
        return db.jdbc.queryForList("""
                SELECT 'column ' || attname || ' ' || format_type(atttypid, atttypmod)
                       || CASE WHEN attnotnull THEN ' not null' ELSE '' END
                FROM pg_attribute WHERE attrelid = 'report'::regclass AND attnum > 0 AND NOT attisdropped
                UNION ALL
                SELECT 'constraint ' || conname || ' ' || pg_get_constraintdef(oid)
                       || CASE WHEN convalidated THEN '' ELSE ' NOT VALID' END
                FROM pg_constraint WHERE conrelid = 'report'::regclass
                UNION ALL
                SELECT 'trigger ' || tgname FROM pg_trigger WHERE tgrelid = 'report'::regclass AND NOT tgisinternal
                UNION ALL
                SELECT 'index ' || indexdef FROM pg_indexes WHERE tablename = 'report'
                ORDER BY 1
                """, String.class);
    }

    /**
     * Writers as 1.0.0 (no source_type) and 1.1.0 (source_type set by the application) and a
     * track reader, each on its own connection, each statement timed. Any exception is a failure.
     */
    private static final class Traffic implements AutoCloseable {

        private final Db db;
        private final ExecutorService pool = Executors.newCachedThreadPool();
        private final Map<String, AtomicBoolean> running = new ConcurrentHashMap<>();
        final AtomicLong writes = new AtomicLong();
        final AtomicLong reads = new AtomicLong();
        private final AtomicLong longestNanos = new AtomicLong();
        final List<String> failures = Collections.synchronizedList(new ArrayList<>());

        Traffic(Db db) {
            this.db = db;
        }

        void start(String role, int threads) {
            AtomicBoolean flag = running.computeIfAbsent(role, r -> new AtomicBoolean());
            flag.set(true);
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> run(role, flag));
            }
        }

        private void run(String role, AtomicBoolean flag) {
            String appName = V1_1.equals(role) ? "geofence-alert-backend/1.1.0 test" : null;
            try (Connection con = db.connect(appName)) {
                while (flag.get()) {
                    long t0 = System.nanoTime();
                    try {
                        switch (role) {
                            case V1_0 -> writeAs10(con);
                            case V1_1 -> writeAs11(con);
                            default -> read(con);
                        }
                    } catch (SQLException e) {
                        failures.add(role + ": " + e.getMessage());
                    }
                    longestNanos.accumulateAndGet(System.nanoTime() - t0, Math::max);
                    Thread.sleep(2);
                }
            } catch (Exception e) {
                failures.add(role + ": " + e);
            }
        }

        private static String anySource() {
            return SOURCES.get(ThreadLocalRandom.current().nextInt(SOURCES.size()));
        }

        /** The 1.0.0 insert: it does not know the column. */
        private void writeAs10(Connection con) throws SQLException {
            try (PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source)
                    SELECT gen_random_uuid()::text, 'CR1-W', now(), 10, 10, ? FROM generate_series(1, 20)
                    ON CONFLICT (report_id) DO NOTHING
                    """)) {
                ps.setString(1, anySource());
                ps.executeUpdate();
            }
            writes.incrementAndGet();
        }

        /** The 1.1.0 insert: the application sets the source type. */
        private void writeAs11(Connection con) throws SQLException {
            String source = anySource();
            try (PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO report (report_id, asset_id, observed_at, lat, lon, source, source_type)
                    SELECT gen_random_uuid()::text, 'CR1-W', now(), 10, 10, ?, ? FROM generate_series(1, 20)
                    ON CONFLICT (report_id) DO NOTHING
                    """)) {
                ps.setString(1, source);
                ps.setString(2, SourceType.of(source).name());
                ps.executeUpdate();
            }
            writes.incrementAndGet();
        }

        private void read(Connection con) throws SQLException {
            try (Statement st = con.createStatement()) {
                st.executeQuery("SELECT report_id, observed_at, lat, lon, source FROM report"
                        + " WHERE asset_id = 'CR1-7' ORDER BY observed_at, report_id LIMIT 100").close();
            }
            reads.incrementAndGet();
        }

        void awaitMoreWrites(long n) throws InterruptedException {
            long target = writes.get() + n;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (writes.get() < target) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("writers stalled; failures: " + failures);
                }
                Thread.sleep(10);
            }
        }

        void stop(String role) throws InterruptedException {
            AtomicBoolean flag = running.get(role);
            if (flag != null) {
                flag.set(false);
            }
            Thread.sleep(200); // lets the writers close their connections
        }

        void stopAll() throws InterruptedException {
            running.values().forEach(flag -> flag.set(false));
            pool.shutdown();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }

        long longestMillis() {
            return TimeUnit.NANOSECONDS.toMillis(longestNanos.get());
        }

        @Override
        public void close() throws InterruptedException {
            stopAll();
        }
    }
}
