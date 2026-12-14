package com.coditas.visitortracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.support.TestImages;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

/**
 * FR-PR-10 / acceptance criterion 4: structured logs never contain names, phones, emails, ID numbers or request bodies.
 * Runs a real candidate through check-in (good and bad requests), exit, purge, erasure and ID reveal with every logger at
 * its most verbose, then looks for the personal values in every log line, argument and stack trace.
 */
class NoPersonalDataInLogsTest extends PrivacyTestBase {
    private static final String NAME = "Zoltan Quibblesworth", PHONE = "9123456780", MAIL = "zoltan.quibble@leakcheck.test", ID = "LEAKCHECK-77889900";
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    /** Our own code at its most verbose, everything else at the production default (INFO). */
    private static final List<String> LOGGERS = List.of(Logger.ROOT_LOGGER_NAME, "com.coditas", "org.springframework", "org.quartz");
    private final java.util.Map<String, Level> old = new java.util.HashMap<>();
    private Logger root;

    @BeforeEach
    void capture() {
        root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        for (String n : LOGGERS) {
            Logger l = (Logger) LoggerFactory.getLogger(n);
            old.put(n, l.getLevel());
            l.setLevel(n.equals("com.coditas") ? Level.TRACE : Level.INFO);
        }
        appender.start();
        root.addAppender(appender);
    }

    @AfterEach
    void release() {
        root.detachAppender(appender);
        for (String n : LOGGERS) ((Logger) LoggerFactory.getLogger(n)).setLevel(old.get(n));
        appender.stop();
    }

    private String everythingLogged() {
        StringBuilder sb = new StringBuilder();
        for (ILoggingEvent e : new ArrayList<>(appender.list)) {
            sb.append(e.getFormattedMessage()).append('\n').append(e.getMDCPropertyMap()).append('\n');
            for (IThrowableProxy t = e.getThrowableProxy(); t != null; t = t.getCause()) sb.append(t.getClassName()).append(": ").append(t.getMessage()).append('\n');
        }
        return sb.toString();
    }

    private String json(UUID room, String name, String phone, String mail) {
        return """
                {"clientRequestId":"%s","fullName":"%s","phone":"%s","email":"%s","idProofType":"PASSPORT","idProofNumber":"%s",
                 "position":"QA","interviewerId":"%s","roomId":"%s","allottedMinutes":45,"confirmRoomConflict":false,"noticeAcknowledged":true}
                """.formatted(UUID.randomUUID(), name, phone, mail, ID, ivy.id(), room);
    }

    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder checkIn(String data, String type, byte[] photo) {
        var b = multipart("/api/guard/check-ins");
        b.file(new MockMultipartFile("data", "data.json", "application/json", data.getBytes()));
        b.file(new MockMultipartFile("photo", "photo", type, photo));
        return (org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder) as(b, guard);
    }

    @Test
    void noCandidateDataIsLoggedDuringAFullLifecycle() throws Exception {
        // a good check-in, a duplicate (409), a request with a broken photo (415) and one for a room that does not exist
        mvc.perform(checkIn(json(roomA, NAME, PHONE, MAIL), "image/png", TestImages.png(300, 200))).andReturn();
        mvc.perform(checkIn(json(roomA, NAME, PHONE, MAIL), "image/png", TestImages.png(300, 200))).andReturn();
        mvc.perform(checkIn(json(roomA, NAME + "2", "9123456781", "other." + MAIL), "image/png", "not an image".getBytes())).andReturn();
        mvc.perform(checkIn(json(UUID.randomUUID(), NAME + "3", "9123456782", "third." + MAIL), "image/png", TestImages.png(300, 200))).andReturn();
        mvc.perform(as(multipart("/api/guard/check-ins").file(new MockMultipartFile("data", "d", "application/json", ("{\"fullName\":\"" + NAME + "\"").getBytes())), guard)).andReturn();
        UUID candidate = jdbc.sql("SELECT id FROM candidates WHERE phone = :p").param("p", PHONE).query(UUID.class).single();
        UUID interview = jdbc.sql("SELECT id FROM interviews WHERE candidate_id = :c").param("c", candidate).query(UUID.class).single();

        mvc.perform(as(get("/api/guard/interviews"), guard)).andReturn();
        mvc.perform(as(get("/api/interviews/" + interview + "/photo"), guard)).andReturn();
        mvc.perform(as(post("/api/interviews/" + interview + "/exit").contentType(MediaType.APPLICATION_JSON).content("{}"), guard)).andReturn();
        mvc.perform(as(get("/api/admin/privacy/candidates").param("q", NAME), admin)).andReturn();
        mvc.perform(as(get("/api/admin/candidates/" + candidate + "/id-number"), admin)).andReturn();
        mvc.perform(as(get("/api/admin/interviews/" + interview), admin)).andReturn();
        mvc.perform(as(get("/api/admin/exports/interviews").param("from", "2020-01-01").param("to", "2020-02-01").param("includeContact", "true"), admin)).andReturn();
        mvc.perform(as(post("/api/admin/candidates/" + candidate + "/erase").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"asked\"}"), admin)).andReturn();
        jdbc.sql("UPDATE interviews SET exited_at = now() - interval '200 days'").update();
        // a second candidate goes through the nightly purge, including an error on the way
        Seeded old = seed(NAME + " Old", Duration.ofDays(120), ivy, ID + "-OLD");
        retention.run(Actor.system("Retention job"), "SCHEDULED", false);
        retention.run(Actor.system("Retention job"), "SCHEDULED", true);

        assertThat(appender.list).as("the capture works: something was logged").isNotEmpty();
        String logged = everythingLogged();
        for (String secret : List.of("Zoltan", "Quibblesworth", PHONE, "9123456781", "zoltan.quibble", "leakcheck.test", "LEAKCHECK", "77889900", old.phone(), old.email()))
            assertThat(logged).as("log must not contain '" + secret + "'").doesNotContain(secret);
    }

    @Test
    void theScanReallyCatchesALeak() {
        // guards the guard: if a logger did print a phone number this test class would notice
        org.slf4j.LoggerFactory.getLogger("com.coditas.visitortracker.privacy.leak").info("candidate {} called from {}", NAME, PHONE);
        assertThat(everythingLogged()).contains("Zoltan").contains(PHONE);
        Mockito.reset(); // no state kept; keeps the import used
    }
}
