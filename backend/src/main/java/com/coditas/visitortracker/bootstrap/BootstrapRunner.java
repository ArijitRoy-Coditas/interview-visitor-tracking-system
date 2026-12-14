package com.coditas.visitortracker.bootstrap;

import com.coditas.visitortracker.common.AppProperties;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * First start only: creates the initial Admin (who must change the password at first login).
 * With app.bootstrap.seed-demo=true (DEV ONLY) it also creates a demo guard, two interviewers and four rooms.
 */
@Component
public class BootstrapRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BootstrapRunner.class);
    /** Documented DEV password of the demo accounts. Never enable seed-demo in a real environment. */
    public static final String DEMO_PASSWORD = "Demo-Pass-12345";

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final AppProperties props;

    public BootstrapRunner(JdbcClient jdbc, PasswordEncoder encoder, AppProperties props) {
        this.jdbc = jdbc; this.encoder = encoder; this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        long users = jdbc.sql("SELECT count(*) FROM users").query(Long.class).single();
        if (users == 0) {
            insertUser("Administrator", props.bootstrap().adminEmail(), "ADMIN", props.bootstrap().adminPassword(), true);
            log.warn("Created the initial Admin {} — change the password at first login.", props.bootstrap().adminEmail());
            if (props.bootstrap().seedDemo()) {
                insertUser("Demo Guard", "guard@example.com", "GUARD", DEMO_PASSWORD, false);
                insertUser("Priya Interviewer", "priya@example.com", "INTERVIEWER", DEMO_PASSWORD, false);
                insertUser("Rahul Interviewer", "rahul@example.com", "INTERVIEWER", DEMO_PASSWORD, false);
                for (String r : List.of("Room 1A", "Room 1B", "Room 2A", "Room 3B"))
                    jdbc.sql("INSERT INTO rooms (name) VALUES (:n) ON CONFLICT DO NOTHING").param("n", r).update();
                log.warn("DEMO DATA seeded (guard@example.com, priya@example.com, rahul@example.com; password {}). DEV ONLY.", DEMO_PASSWORD);
            }
        }
    }

    private void insertUser(String name, String email, String role, String password, boolean mustChange) {
        jdbc.sql("""
                INSERT INTO users (name, email, role, password_hash, must_change_password)
                VALUES (:n, lower(:e), :r, :h, :m)
                """).param("n", name).param("e", email).param("r", role).param("h", encoder.encode(password)).param("m", mustChange).update();
    }
}
