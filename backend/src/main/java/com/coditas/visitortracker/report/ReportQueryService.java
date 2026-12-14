package com.coditas.visitortracker.report;

import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.dashboard.AdminInterviewService;
import com.coditas.visitortracker.settings.SettingsService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Read side of Module 09. Every number is defined once, here (spec section 4):
 * <ul>
 *   <li>interviews = checked in inside the range (company time zone);</li>
 *   <li>duration statistics use only NORMAL, not back-dated exits; everything else that has exited is "excluded" (= needs review);</li>
 *   <li>overtime = overtime_started_at set, terminated = terminated_at set, both against all interviews of the range;</li>
 *   <li>acknowledgement time = acknowledged_at - opened_at per alert.</li>
 * </ul>
 */
@Service
public class ReportQueryService {
    // ---- DTOs ---------------------------------------------------------------------------------------------------------

    /** Durations are seconds; null means "no data" (the UI shows a dash, never 0). Percentages are 0-100, one decimal. */
    public record Stats(long interviews, long open, long exited, long normalExits, long excluded, Double avgDurationSeconds,
                        Double medianDurationSeconds, Double p90DurationSeconds, long overtime, Double overtimePct, long terminated,
                        Double terminatedPct, long alerts, long acknowledged, long unanswered, long escalations, Double avgAckSeconds) {}

    public record Range(LocalDate from, LocalDate to, String timeZone, int days) {}
    public record ExtensionUsage(int extensions, long interviews) {}
    public record Summary(Range range, Stats stats, List<ExtensionUsage> extensionUsage, long[] peakHours) {}
    public record BreakdownRow(UUID id, String label, Stats stats) {}
    public record Breakdown(Range range, String dimension, List<BreakdownRow> rows) {}
    public record DayPoint(LocalDate date, Stats stats) {}
    public record TimeSeries(Range range, List<DayPoint> points) {}
    public record ResponseTimes(Range range, long alerts, long acknowledged, long unanswered, long escalations, Double avgSeconds,
                                Double medianSeconds, Double p90Seconds, long byEmailLink, long byDashboard, long byAdminOnBehalf) {}

    public enum Dimension {
        INTERVIEWER("interviewer", "iv.interviewer_id", "u.name", "JOIN users u ON u.id = iv.interviewer_id", "iv.interviewer_id, u.name"),
        ROOM("room", "iv.room_id", "r.name", "JOIN rooms r ON r.id = iv.room_id", "iv.room_id, r.name"),
        /** Positions are free text: "Java Developer" and "java developer " are one row. */
        POSITION("position", "NULL::uuid", "min(btrim(iv.position))", "", "lower(btrim(iv.position))");

        final String name, idExpr, labelExpr, join, groupBy;
        Dimension(String name, String idExpr, String labelExpr, String join, String groupBy) {
            this.name = name; this.idExpr = idExpr; this.labelExpr = labelExpr; this.join = join; this.groupBy = groupBy;
        }
    }

    // ---- SQL building blocks --------------------------------------------------------------------------------------------

    private static final String NORMAL = "(iv.exit_type = 'NORMAL' AND NOT iv.exit_time_backdated)";
    private static final String DUR = "EXTRACT(EPOCH FROM (iv.exited_at - iv.checked_in_at))::float8";

    /** iv = the filtered interviews (cheap: the filter uses ix_iv_checkin). */
    private static String ivCte(ReportScope s) {
        return """
                WITH iv AS (SELECT i.id, i.interviewer_id, i.room_id, i.position, i.checked_in_at, i.exited_at, i.status, i.exit_type,
                                   i.exit_time_backdated, i.overtime_started_at, i.terminated_at, i.extensions_used
                            FROM interviews i WHERE\s""" + s.where() + """
                )
                """;
    }

    /** iv plus al = the alerts of those interviews, one aggregated row per interview. */
    private static String cte(ReportScope s) {
        return ivCte(s).stripTrailing() + """
                ,
                al AS (SELECT a.interview_id, count(*) AS alerts,
                              count(*) FILTER (WHERE a.exhausted_at IS NOT NULL) AS unanswered,
                              count(*) FILTER (WHERE a.escalated_at IS NOT NULL) AS escalations,
                              count(*) FILTER (WHERE a.acknowledged_at IS NOT NULL) AS ack_n,
                              COALESCE(sum(EXTRACT(EPOCH FROM (a.acknowledged_at - a.opened_at))) FILTER (WHERE a.acknowledged_at IS NOT NULL), 0)::float8 AS ack_sum
                       FROM overtime_alerts a JOIN iv ON iv.id = a.interview_id GROUP BY a.interview_id)
                """;
    }

    private static final String AGGREGATES = """
            count(*) AS interviews,
            count(*) FILTER (WHERE iv.status <> 'EXITED') AS open_count,
            count(*) FILTER (WHERE iv.status = 'EXITED') AS exited,
            count(*) FILTER (WHERE\s""" + NORMAL + """
            ) AS normal_exits,
            avg(""" + DUR + """
            ) FILTER (WHERE\s""" + NORMAL + """
            ) AS avg_dur,
            percentile_cont(0.5) WITHIN GROUP (ORDER BY\s""" + DUR + """
            ) FILTER (WHERE\s""" + NORMAL + """
            ) AS med_dur,
            percentile_cont(0.9) WITHIN GROUP (ORDER BY\s""" + DUR + """
            ) FILTER (WHERE\s""" + NORMAL + """
            ) AS p90_dur,
            count(*) FILTER (WHERE iv.overtime_started_at IS NOT NULL) AS overtime,
            count(*) FILTER (WHERE iv.terminated_at IS NOT NULL) AS terminated,
            COALESCE(sum(al.alerts), 0) AS alerts, COALESCE(sum(al.ack_n), 0) AS ack_n, COALESCE(sum(al.unanswered), 0) AS unanswered,
            COALESCE(sum(al.escalations), 0) AS escalations, COALESCE(sum(al.ack_sum), 0)::float8 AS ack_sum
            """;

    private static final String FROM_IV = " FROM iv LEFT JOIN al ON al.interview_id = iv.id ";

    private final JdbcClient jdbc;
    private final SettingsService settings;

    public ReportQueryService(JdbcClient jdbc, SettingsService settings) { this.jdbc = jdbc; this.settings = settings; }

    // ---- validation ---------------------------------------------------------------------------------------------------

    /** Checks the range (required, ordered, at most 366 days) and turns the filter into SQL. Used by reports and export alike. */
    public ReportScope scope(ReportFilter f) {
        if (f.from() == null || f.to() == null) throw ApiException.badRequest("RANGE_REQUIRED", "Choose a from and a to date.");
        if (f.to().isBefore(f.from())) throw ApiException.badRequest("BAD_RANGE", "The from date must not be after the to date.");
        if (ChronoUnit.DAYS.between(f.from(), f.to()) + 1 > ReportFilter.MAX_DAYS)
            throw ApiException.badRequest("RANGE_TOO_LONG", "A report can cover at most " + ReportFilter.MAX_DAYS + " days. Choose a shorter range.");
        ZoneId zone = settings.current().companyTimezone();
        StringBuilder w = new StringBuilder("i.checked_in_at >= :from AND i.checked_in_at < :to");
        Map<String, Object> p = new LinkedHashMap<>();
        var fromUtc = f.from().atStartOfDay(zone).toInstant();
        var toUtc = f.to().plusDays(1).atStartOfDay(zone).toInstant(); // computed in the company zone, so a 23 h or 25 h day is right
        p.put("from", Db.ts(fromUtc));
        p.put("to", Db.ts(toUtc));
        if (f.interviewerId() != null) { w.append(" AND i.interviewer_id = :interviewer"); p.put("interviewer", f.interviewerId()); }
        if (f.roomId() != null) { w.append(" AND i.room_id = :room"); p.put("room", f.roomId()); }
        List<String> statuses = AdminInterviewService.parseStatuses(f.status());
        if (!statuses.isEmpty()) { w.append(" AND i.status IN (:statuses)"); p.put("statuses", statuses); }
        if (f.position() != null && !f.position().isBlank()) {
            w.append(" AND i.position ILIKE :position ESCAPE '\\'");
            p.put("position", "%" + f.position().trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        return new ReportScope(f, zone, fromUtc, toUtc, w.toString(), p);
    }

    private static Range range(ReportScope s) {
        return new Range(s.from(), s.to(), s.zone().getId(), (int) (ChronoUnit.DAYS.between(s.from(), s.to()) + 1));
    }

    // ---- row mapping --------------------------------------------------------------------------------------------------

    private static Double dbl(ResultSet rs, String col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? null : v;
    }

    private static Double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    private static Double pct(long part, long whole) { return whole == 0 ? null : round1(part * 100.0 / whole); }

    static Stats stats(ResultSet rs) throws SQLException {
        long interviews = rs.getLong("interviews"), exited = rs.getLong("exited"), normal = rs.getLong("normal_exits");
        long overtime = rs.getLong("overtime"), terminated = rs.getLong("terminated"), ackN = rs.getLong("ack_n");
        double ackSum = rs.getDouble("ack_sum");
        return new Stats(interviews, rs.getLong("open_count"), exited, normal, exited - normal, dbl(rs, "avg_dur"), dbl(rs, "med_dur"), dbl(rs, "p90_dur"),
                overtime, pct(overtime, interviews), terminated, pct(terminated, interviews), rs.getLong("alerts"), ackN, rs.getLong("unanswered"),
                rs.getLong("escalations"), ackN == 0 ? null : ackSum / ackN);
    }

    // ---- reports ------------------------------------------------------------------------------------------------------

    public Summary summary(ReportFilter f) {
        ReportScope s = scope(f);
        Stats stats = jdbc.sql(cte(s) + "SELECT " + AGGREGATES + FROM_IV).params(s.params()).query((rs, n) -> stats(rs)).single();

        List<ExtensionUsage> usage = jdbc.sql(cte(s) + "SELECT iv.extensions_used AS e, count(*) AS n FROM iv GROUP BY iv.extensions_used ORDER BY 1")
                .params(s.params()).query((rs, n) -> new ExtensionUsage(rs.getInt("e"), rs.getLong("n"))).list();
        // the common 0 / 1 / 2 are always shown, even when nobody used them
        List<ExtensionUsage> padded = new ArrayList<>();
        int top = Math.max(2, usage.isEmpty() ? 0 : usage.get(usage.size() - 1).extensions());
        for (int e = 0; e <= top; e++) {
            int ee = e;
            padded.add(new ExtensionUsage(e, usage.stream().filter(u -> u.extensions() == ee).mapToLong(ExtensionUsage::interviews).sum()));
        }

        long[] peak = new long[24];
        jdbc.sql(cte(s) + "SELECT EXTRACT(HOUR FROM (iv.checked_in_at AT TIME ZONE :tz))::int AS h, count(*) AS n FROM iv GROUP BY 1")
                .params(s.params()).param("tz", s.zone().getId()).query((rs, n) -> { peak[rs.getInt("h")] = rs.getLong("n"); return null; }).list();
        return new Summary(range(s), stats, padded, peak);
    }

    public Breakdown breakdown(ReportFilter f, Dimension d) {
        ReportScope s = scope(f);
        List<BreakdownRow> rows = jdbc.sql(cte(s) + "SELECT " + d.idExpr + " AS key_id, " + d.labelExpr + " AS label, " + AGGREGATES + FROM_IV + d.join
                + " GROUP BY " + d.groupBy + " ORDER BY count(*) DESC, 2").params(s.params())
                .query((rs, n) -> new BreakdownRow(Db.uuid(rs, "key_id"), rs.getString("label"), stats(rs))).list();
        return new Breakdown(range(s), d.name, rows);
    }

    /** One point per company-zone day of the range; days without check-ins are present with zero interviews and no averages. */
    public TimeSeries byDay(ReportFilter f) {
        ReportScope s = scope(f);
        Map<LocalDate, Stats> found = new LinkedHashMap<>();
        jdbc.sql(cte(s) + "SELECT CAST((iv.checked_in_at AT TIME ZONE :tz) AS date) AS day, " + AGGREGATES + FROM_IV + " GROUP BY 1 ORDER BY 1")
                .params(s.params()).param("tz", s.zone().getId()).query((rs, n) -> {
                    found.put(rs.getObject("day", LocalDate.class), stats(rs));
                    return null;
                }).list();
        Stats empty = new Stats(0, 0, 0, 0, 0, null, null, null, 0, null, 0, null, 0, 0, 0, 0, null);
        List<DayPoint> points = new ArrayList<>();
        for (LocalDate d = s.from(); !d.isAfter(s.to()); d = d.plusDays(1)) points.add(new DayPoint(d, found.getOrDefault(d, empty)));
        return new TimeSeries(range(s), points);
    }

    public ResponseTimes responseTimes(ReportFilter f) {
        ReportScope s = scope(f);
        String sec = "EXTRACT(EPOCH FROM (a.acknowledged_at - a.opened_at))::float8";
        return jdbc.sql(ivCte(s) + """
                SELECT count(*) AS alerts,
                       count(*) FILTER (WHERE a.acknowledged_at IS NOT NULL) AS acknowledged,
                       count(*) FILTER (WHERE a.exhausted_at IS NOT NULL) AS unanswered,
                       count(*) FILTER (WHERE a.escalated_at IS NOT NULL) AS escalations,
                       avg(""" + sec + """
                ) AS avg_s,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY\s""" + sec + """
                ) FILTER (WHERE a.acknowledged_at IS NOT NULL) AS med_s,
                       percentile_cont(0.9) WITHIN GROUP (ORDER BY\s""" + sec + """
                ) FILTER (WHERE a.acknowledged_at IS NOT NULL) AS p90_s,
                       count(*) FILTER (WHERE a.ack_method = 'EMAIL_LINK') AS by_email,
                       count(*) FILTER (WHERE a.ack_method = 'DASHBOARD') AS by_dashboard,
                       count(*) FILTER (WHERE a.ack_method = 'ADMIN_ON_BEHALF') AS by_admin
                FROM overtime_alerts a JOIN iv ON iv.id = a.interview_id
                """).params(s.params()).query((rs, n) -> new ResponseTimes(range(s), rs.getLong("alerts"), rs.getLong("acknowledged"),
                rs.getLong("unanswered"), rs.getLong("escalations"), dbl(rs, "avg_s"), dbl(rs, "med_s"), dbl(rs, "p90_s"),
                rs.getLong("by_email"), rs.getLong("by_dashboard"), rs.getLong("by_admin"))).single();
    }
}
