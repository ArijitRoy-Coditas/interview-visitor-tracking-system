package com.coditas.visitortracker.dashboard;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.interview.InterviewCard;
import com.coditas.visitortracker.interview.InterviewCardService;
import com.coditas.visitortracker.interview.InterviewStatus;
import com.coditas.visitortracker.settings.SettingsService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Read side of the Admin dashboard (Module 08): KPI tiles, the filterable interview table, needs-review and the detail drawer. */
@Service
public class AdminInterviewService {
    // ---- DTOs ---------------------------------------------------------------------------------------------------------

    public record Kpis(long insideNow, long overtime, long terminated, long checkInsToday, long emailsFailed, long unacknowledgedAlerts,
                       Instant serverNow) {}

    /** All filters optional. status = comma-separated InterviewStatus names. sort = "field,asc|desc". */
    public record Filter(LocalDate from, LocalDate to, UUID interviewerId, UUID roomId, String status, String q, String sort) {}

    public record Page<T>(List<T> items, long total, int page, int size) {}

    public record ReviewItem(InterviewCard card, List<String> reasons) {}

    public record Candidate(String phone, String email, String idProofType, String idProofLast4, boolean purged) {}
    public record Extension(int extensionNo, int minutes, String extendedBy, Instant extendedAt, Instant previousDeadline, Instant newDeadline) {}
    public record AlertRow(UUID id, int cycleNo, String status, Instant openedAt, Instant closedAt, String closeReason, int remindersSent,
                           int maxReminders, Instant escalatedAt, Instant exhaustedAt, Instant acknowledgedAt, String acknowledgedBy, String ackMethod) {}
    public record EmailRow(UUID id, String type, String status, String to, String subject, int attempts, Instant createdAt, Instant sentAt) {}
    public record Detail(InterviewCard card, Candidate candidate, String checkedInBy, String exitedBy, String exitNote,
                         List<Extension> extensions, List<AlertRow> alerts, List<EmailRow> emails) {}

    // ---- SQL building blocks --------------------------------------------------------------------------------------------

    /** A failed email nobody has sent again (a re-send that is pending or sent resolves the failure). */
    private static final String FAILED_UNRESOLVED = """
            e.status = 'FAILED' AND NOT EXISTS (SELECT 1 FROM email_outbox r WHERE r.related_email_id = e.id AND r.status IN ('PENDING','SENDING','SENT'))""";
    private static final String HAS_FAILED_EMAIL =
            "EXISTS (SELECT 1 FROM email_outbox e WHERE e.interview_id = i.id AND " + FAILED_UNRESOLVED + ")";
    private static final String HAS_EXHAUSTED_ALERT =
            "EXISTS (SELECT 1 FROM overtime_alerts x WHERE x.interview_id = i.id AND x.exhausted_at IS NOT NULL)";

    private static final String STATUS_URGENCY = """
            CASE i.status WHEN 'TERMINATED' THEN 0 WHEN 'OVERTIME' THEN 1 WHEN 'EXTENDED' THEN 2 WHEN 'IN_INTERVIEW' THEN 3
                          WHEN 'CHECKED_IN' THEN 4 ELSE 5 END""";
    private static final Map<String, String> SORTS = Map.of(
            "checkedInAt", "i.checked_in_at", "deadline", "i.deadline_at", "ref", "i.public_ref", "status", STATUS_URGENCY,
            "candidate", "lower(c.full_name)", "interviewer", "lower(u.name)", "room", "lower(r.name)");

    public static final int NEEDS_REVIEW_DEFAULT_DAYS = 7, NEEDS_REVIEW_MAX_DAYS = 90, MAX_PAGE_SIZE = 100;

    private final JdbcClient jdbc;
    private final InterviewCardService cards;
    private final SettingsService settings;
    private final Clock clock;

    public AdminInterviewService(JdbcClient jdbc, InterviewCardService cards, SettingsService settings, Clock clock) {
        this.jdbc = jdbc; this.cards = cards; this.settings = settings; this.clock = clock;
    }

    private ZoneId zone() { return settings.current().companyTimezone(); }

    private static int size(int size) { return Math.min(Math.max(size, 1), MAX_PAGE_SIZE); }

    // ---- KPI tiles ----------------------------------------------------------------------------------------------------

    public Kpis kpis() {
        Instant now = clock.instant();
        ZoneId zone = zone();
        LocalDate today = now.atZone(zone).toLocalDate();
        Instant dayStart = today.atStartOfDay(zone).toInstant(), dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant();
        // "emails failed" looks at the last 7 days, like the Email log statistics: an old failure must not nag forever
        return jdbc.sql("""
                SELECT (SELECT count(*) FROM interviews WHERE status <> 'EXITED') AS inside_now,
                       (SELECT count(*) FROM interviews WHERE status = 'OVERTIME') AS overtime,
                       (SELECT count(*) FROM interviews WHERE status = 'TERMINATED') AS terminated,
                       (SELECT count(*) FROM interviews WHERE checked_in_at >= :ds AND checked_in_at < :de) AS today,
                       (SELECT count(*) FROM email_outbox e WHERE e.created_at >= :since AND\s""" + FAILED_UNRESOLVED + """
                       ) AS emails_failed,
                       (SELECT count(*) FROM overtime_alerts a JOIN interviews i ON i.id = a.interview_id
                         WHERE a.status = 'OPEN' AND i.status <> 'EXITED') AS unacked
                """).param("ds", Db.ts(dayStart)).param("de", Db.ts(dayEnd)).param("since", Db.ts(now.minus(7, ChronoUnit.DAYS)))
                .query((rs, n) -> new Kpis(rs.getLong("inside_now"), rs.getLong("overtime"), rs.getLong("terminated"), rs.getLong("today"),
                        rs.getLong("emails_failed"), rs.getLong("unacked"), now)).single();
    }

    // ---- the interview table --------------------------------------------------------------------------------------------

    private record Where(String sql, Map<String, Object> params) {}

    private Where where(Filter f) {
        StringBuilder w = new StringBuilder("1=1");
        Map<String, Object> p = new LinkedHashMap<>();
        ZoneId zone = zone();
        if (f.from() != null) { w.append(" AND i.checked_in_at >= :from"); p.put("from", Db.ts(f.from().atStartOfDay(zone).toInstant())); }
        if (f.to() != null) { w.append(" AND i.checked_in_at < :to"); p.put("to", Db.ts(f.to().plusDays(1).atStartOfDay(zone).toInstant())); }
        if (f.interviewerId() != null) { w.append(" AND i.interviewer_id = :interviewer"); p.put("interviewer", f.interviewerId()); }
        if (f.roomId() != null) { w.append(" AND i.room_id = :room"); p.put("room", f.roomId()); }
        List<String> statuses = parseStatuses(f.status());
        if (!statuses.isEmpty()) { w.append(" AND i.status IN (:statuses)"); p.put("statuses", statuses); }
        if (f.q() != null && !f.q().isBlank()) {
            // %, _ and \ typed by the user are literal characters, not wildcards
            String like = "%" + f.q().trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            w.append(" AND (c.full_name ILIKE :q ESCAPE '\\' OR i.public_ref ILIKE :q ESCAPE '\\' OR i.position ILIKE :q ESCAPE '\\')");
            p.put("q", like);
        }
        return new Where(w.toString(), p);
    }

    public static List<String> parseStatuses(String csv) {
        if (csv == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String s : Arrays.stream(csv.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList()) {
            try { out.add(InterviewStatus.valueOf(s.toUpperCase(Locale.ROOT)).name()); }
            catch (IllegalArgumentException e) { throw ApiException.badRequest("BAD_STATUS", "Unknown status: " + s); }
        }
        return out;
    }

    /** "checkedInAt,desc" -> "i.checked_in_at DESC, i.id" (whitelisted: nothing the client sends reaches the SQL text). */
    static String orderBy(String sort) {
        String field = "checkedInAt";
        boolean desc = true;
        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split(",", 2);
            field = parts[0].trim();
            if (parts.length > 1) {
                String dir = parts[1].trim().toLowerCase(Locale.ROOT);
                if (dir.equals("asc")) desc = false;
                else if (dir.equals("desc")) desc = true;
                else throw ApiException.badRequest("BAD_SORT", "Sort direction must be asc or desc.");
            } else desc = false;
        }
        String column = SORTS.get(field);
        if (column == null) throw ApiException.badRequest("BAD_SORT", "Cannot sort by " + field + ".");
        return "ORDER BY " + column + (desc ? " DESC" : " ASC") + ", i.id";
    }

    private static final String COUNT_FROM = """
            SELECT count(*) FROM interviews i
            JOIN candidates c ON c.id = i.candidate_id JOIN rooms r ON r.id = i.room_id JOIN users u ON u.id = i.interviewer_id
            """;

    public Page<InterviewCard> search(Filter f, int page, int size) {
        Where w = where(f);
        String order = orderBy(f.sort());
        int sz = size(size), pg = Math.max(page, 0);
        long total = jdbc.sql(COUNT_FROM + " WHERE " + w.sql()).params(w.params()).query(Long.class).single();
        List<InterviewCard> items = cards.query(w.sql(), w.params(), order + " LIMIT " + sz + " OFFSET " + (long) pg * sz);
        return new Page<>(items, total, pg, sz);
    }

    // ---- needs review -----------------------------------------------------------------------------------------------------

    /** Auto-closed, force-exited, back-dated exits, exhausted alerts and failed emails of interviews checked in during the last `days`. */
    public Page<ReviewItem> needsReview(int days, int page, int size) {
        int d = Math.min(Math.max(days, 1), NEEDS_REVIEW_MAX_DAYS), sz = size(size), pg = Math.max(page, 0);
        Map<String, Object> p = Map.of("since", Db.ts(clock.instant().minus(d, ChronoUnit.DAYS)));
        String cond = "i.checked_in_at >= :since AND (i.exit_type IN ('AUTO_CLOSED','ADMIN_FORCED') OR i.exit_time_backdated OR "
                + HAS_EXHAUSTED_ALERT + " OR " + HAS_FAILED_EMAIL + ")";
        long total = jdbc.sql(COUNT_FROM + " WHERE " + cond).params(p).query(Long.class).single();
        List<InterviewCard> items = cards.query(cond, p, "ORDER BY i.checked_in_at DESC, i.id LIMIT " + sz + " OFFSET " + (long) pg * sz);
        Map<UUID, List<String>> reasons = reasons(items.stream().map(InterviewCard::id).toList());
        return new Page<>(items.stream().map(c -> new ReviewItem(c, reasons.getOrDefault(c.id(), List.of()))).toList(), total, pg, sz);
    }

    private Map<UUID, List<String>> reasons(List<UUID> ids) {
        Map<UUID, List<String>> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.sql("SELECT i.id, i.exit_type, i.exit_time_backdated, " + HAS_EXHAUSTED_ALERT + " AS exhausted, " + HAS_FAILED_EMAIL
                + " AS failed FROM interviews i WHERE i.id IN (:ids)").param("ids", ids).query((rs, n) -> {
            List<String> r = new ArrayList<>();
            String exit = rs.getString("exit_type");
            if ("AUTO_CLOSED".equals(exit)) r.add("AUTO_CLOSED");
            if ("ADMIN_FORCED".equals(exit)) r.add("ADMIN_FORCED");
            if (rs.getBoolean("exit_time_backdated")) r.add("BACKDATED_EXIT");
            if (rs.getBoolean("exhausted")) r.add("ALERT_EXHAUSTED");
            if (rs.getBoolean("failed")) r.add("EMAIL_FAILED");
            out.put(Db.uuid(rs, "id"), r);
            return null;
        }).list();
        return out;
    }

    // ---- detail drawer ------------------------------------------------------------------------------------------------------

    public Detail detail(UUID id) {
        InterviewCard card = cards.get(id);
        Candidate candidate = jdbc.sql("""
                SELECT c.phone, c.email, c.id_proof_type, c.id_proof_last4, c.purged_at FROM interviews i JOIN candidates c ON c.id = i.candidate_id
                WHERE i.id = :id""").param("id", id).query((rs, n) -> new Candidate(rs.getString("phone"), rs.getString("email"),
                rs.getString("id_proof_type"), rs.getString("id_proof_last4"), rs.getObject("purged_at") != null)).single();
        Map<String, String> who = jdbc.sql("""
                SELECT cb.name AS checked_in_by, eb.name AS exited_by, i.exit_note FROM interviews i
                JOIN users cb ON cb.id = i.checked_in_by LEFT JOIN users eb ON eb.id = i.exited_by WHERE i.id = :id""")
                .param("id", id).query((rs, n) -> {
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put("checkedInBy", rs.getString("checked_in_by"));
                    m.put("exitedBy", rs.getString("exited_by"));
                    m.put("exitNote", rs.getString("exit_note"));
                    return m;
                }).single();
        List<Extension> extensions = jdbc.sql("""
                SELECT x.extension_no, x.minutes, u.name, x.extended_at, x.previous_deadline, x.new_deadline FROM interview_extensions x
                JOIN users u ON u.id = x.extended_by WHERE x.interview_id = :id ORDER BY x.extension_no""").param("id", id)
                .query((rs, n) -> new Extension(rs.getInt("extension_no"), rs.getInt("minutes"), rs.getString("name"), Db.instant(rs, "extended_at"),
                        Db.instant(rs, "previous_deadline"), Db.instant(rs, "new_deadline"))).list();
        List<AlertRow> alerts = jdbc.sql("""
                SELECT a.*, u.name AS ack_by FROM overtime_alerts a LEFT JOIN users u ON u.id = a.acknowledged_by
                WHERE a.interview_id = :id ORDER BY a.cycle_no""").param("id", id)
                .query((rs, n) -> new AlertRow(Db.uuid(rs, "id"), rs.getInt("cycle_no"), rs.getString("status"), Db.instant(rs, "opened_at"),
                        Db.instant(rs, "closed_at"), rs.getString("close_reason"), rs.getInt("reminders_sent"), rs.getInt("max_reminders"),
                        Db.instant(rs, "escalated_at"), Db.instant(rs, "exhausted_at"), Db.instant(rs, "acknowledged_at"),
                        rs.getString("ack_by"), rs.getString("ack_method"))).list();
        List<EmailRow> emails = jdbc.sql("""
                SELECT id, type, status, to_address, subject, attempts, created_at, sent_at FROM email_outbox
                WHERE interview_id = :id ORDER BY created_at, id""").param("id", id)
                .query((rs, n) -> new EmailRow(Db.uuid(rs, "id"), rs.getString("type"), rs.getString("status"), rs.getString("to_address"),
                        rs.getString("subject"), rs.getInt("attempts"), Db.instant(rs, "created_at"), Db.instant(rs, "sent_at"))).list();
        return new Detail(card, candidate, who.get("checkedInBy"), who.get("exitedBy"), who.get("exitNote"), extensions, alerts, emails);
    }
}
