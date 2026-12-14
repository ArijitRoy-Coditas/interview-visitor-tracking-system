package com.coditas.visitortracker.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Locating, creating and wiping the throw-away PostgreSQL database used by the DB-backed tests. */
public final class TestDatabase {
    private TestDatabase() {}

    public static String url() { return env("TEST_DB_URL", "jdbc:postgresql://localhost:5434/visitor_tracker_test"); }
    public static String user() { return env("TEST_DB_USER", "visitor"); }
    public static String password() { return env("TEST_DB_PASSWORD", "visitor_dev_pw"); }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v;
    }

    /** True when the test database is reachable (it is created on the fly if only the server is up). */
    public static boolean available() {
        try {
            DriverManager.setLoginTimeout(3);
            try (Connection c = DriverManager.getConnection(url(), user(), password())) {
                return c.isValid(2);
            }
        } catch (Exception first) {
            return createIfMissing();
        }
    }

    private static boolean createIfMissing() {
        try {
            String url = url();
            int slash = url.lastIndexOf('/');
            String dbName = url.substring(slash + 1).split("\\?")[0];
            if (!dbName.matches("[A-Za-z0-9_]+") || !dbName.contains("test")) return false; // never touch a non-test database
            try (Connection c = DriverManager.getConnection(url.substring(0, slash + 1) + "postgres", user(), password());
                 Statement st = c.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT 1 FROM pg_database WHERE datname = '" + dbName + "'")) {
                    if (!rs.next()) st.execute("CREATE DATABASE " + dbName);
                }
            }
            try (Connection c = DriverManager.getConnection(url(), user(), password())) { return c.isValid(2); }
        } catch (Exception e) {
            return false;
        }
    }

    public static void truncateAll(JdbcClient jdbc) {
        String db = jdbc.sql("SELECT current_database()").query(String.class).single();
        if (!db.contains("test")) throw new IllegalStateException("Refusing to wipe database '" + db + "': not a test database");
        jdbc.sql("""
                TRUNCATE email_attempts, email_outbox, interview_extensions, overtime_alerts, interviews, candidates, ref_counters,
                         rooms, user_tokens, app_settings, audit_log, users,
                         spring_session_attributes, spring_session,
                         qrtz_fired_triggers, qrtz_simple_triggers, qrtz_cron_triggers, qrtz_simprop_triggers, qrtz_blob_triggers,
                         qrtz_triggers, qrtz_job_details
                RESTART IDENTITY CASCADE
                """).update();
    }
}
