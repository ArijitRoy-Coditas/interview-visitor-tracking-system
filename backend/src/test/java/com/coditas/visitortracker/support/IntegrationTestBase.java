package com.coditas.visitortracker.support;

import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.doNothing;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.auth.AuthService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewCommandService;
import com.coditas.visitortracker.interview.InterviewRepository;
import com.coditas.visitortracker.notification.OutboxWorker;
import com.coditas.visitortracker.settings.SettingsService;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRepository;
import com.coditas.visitortracker.user.UserRow;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Base class of every DB-backed test. One shared Spring context (real services + real PostgreSQL "visitor_tracker_test",
 * fake clock, fake email sender, no scheduled jobs, Quartz not started). The whole class is SKIPPED, not failed, when
 * the database cannot be reached. Every test starts from empty tables.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfraConfig.class)
public abstract class IntegrationTestBase {
    public static final String PASSWORD = "Valid-Pass-4711";

    @BeforeAll
    static void requireDatabase() {
        assumeTrue(TestDatabase.available(), "PostgreSQL test database not reachable (" + TestDatabase.url() + ") - DB-backed tests skipped");
    }

    @Autowired protected JdbcClient jdbc;
    @Autowired protected MutableClock clock;
    @Autowired protected FakeEmailSender mail;
    @Autowired protected TestEventLog events;
    @Autowired protected UserRepository users;
    @Autowired protected PasswordEncoder encoder;
    @Autowired protected SettingsService settingsService;
    @Autowired protected InterviewCommandService commands;
    @Autowired protected InterviewRepository interviewRepo;
    @SpyBean protected OutboxWorker outboxWorker;

    @BeforeEach
    void resetState() {
        TestDatabase.truncateAll(jdbc);
        clock.reset();
        mail.reset();
        events.clear();
        ReflectionTestUtils.setField(settingsService, "cached", null);
        doNothing().when(outboxWorker).wake(); // emails stay PENDING until a test runs the worker itself
    }

    // ---- data helpers ---------------------------------------------------------------------------------------------

    protected UserRow createUser(Role role, String name, String email) { return createUser(role, name, email, PASSWORD, false); }

    protected UserRow createUser(Role role, String name, String email, String password, boolean mustChange) {
        UUID id = users.insert(name, email, null, role, encoder.encode(password), null);
        users.setPassword(id, encoder.encode(password), mustChange);
        return users.findById(id).orElseThrow();
    }

    protected static AuthUser principal(UserRow u) { return AuthService.principal(u); }

    protected static UsernamePasswordAuthenticationToken authToken(UserRow u) {
        return new UsernamePasswordAuthenticationToken(principal(u), null, List.of(new SimpleGrantedAuthority("ROLE_" + u.role().name())));
    }

    protected UUID createRoom(String name) {
        return jdbc.sql("INSERT INTO rooms (name) VALUES (:n) RETURNING id").param("n", name).query(UUID.class).single();
    }

    protected UUID createCandidate(String name, String phone, String email) {
        return jdbc.sql("INSERT INTO candidates (full_name, phone, email) VALUES (:n, :p, :e) RETURNING id")
                .param("n", name).param("p", phone).param("e", email).query(UUID.class).single();
    }

    private int candidateSeq = 0;

    /** A checked-in interview created through the real command (CHECKED_IN, deadline = now + minutes). */
    protected Interview checkIn(UserRow guard, UserRow interviewer, UUID roomId, int minutes) {
        int n = ++candidateSeq;
        UUID cand = createCandidate("Candidate " + n, "90000000" + String.format("%02d", n), "cand" + n + "@mail.test");
        return commands.createCheckedIn(UUID.randomUUID(), cand, "Developer", interviewer.id(), roomId, minutes, true, principal(guard), false);
    }

    protected void putSetting(String key, String value) {
        jdbc.sql("INSERT INTO app_settings (key, value) VALUES (:k, :v) ON CONFLICT (key) DO UPDATE SET value = :v")
                .param("k", key).param("v", value).update();
        ReflectionTestUtils.setField(settingsService, "cached", null);
    }

    // ---- assertions helpers ----------------------------------------------------------------------------------------

    protected int auditCount(AuditAction action) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE action = :a").param("a", action.name()).query(Integer.class).single();
    }

    protected List<Map<String, Object>> audit(AuditAction action) {
        return jdbc.sql("SELECT * FROM audit_log WHERE action = :a ORDER BY id").param("a", action.name()).query().listOfRows();
    }

    protected int count(String sql) { return jdbc.sql(sql).query(Integer.class).single(); }
}
