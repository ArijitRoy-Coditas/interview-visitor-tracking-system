package com.coditas.visitortracker.report;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.report.export.CsvExportWriter;
import com.coditas.visitortracker.report.export.ExportWriter;
import com.coditas.visitortracker.report.export.XlsxExportWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Interview export (CSV / XLSX). The request is validated, counted against the 50 000-row cap and audited BEFORE any byte is
 * sent, so a refusal is a normal JSON error; the rows are then streamed from a database cursor and never held in memory.
 * Phone, email and the ID number: phone/email only on request, the ID number and the photo never.
 */
@Service
public class ExportService {
    public static final int MAX_ROWS = 50_000;
    private static final int FETCH_SIZE = 500;

    public enum Format {
        CSV("text/csv; charset=UTF-8", "csv"),
        XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx");

        public final String contentType, extension;
        Format(String contentType, String extension) { this.contentType = contentType; this.extension = extension; }

        public static Format parse(String s) {
            if (s == null || s.isBlank()) return CSV;
            try { return valueOf(s.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException e) { throw ApiException.badRequest("BAD_FORMAT", "Format must be csv or xlsx."); }
        }
    }

    /** A request that passed every check and is already audited. */
    public record Prepared(ReportScope scope, Format format, boolean includeContact, long rows, String filename) {}

    private static final String FROM_WHERE = " FROM interviews i JOIN candidates c ON c.id = i.candidate_id JOIN users u ON u.id = i.interviewer_id "
            + "JOIN rooms r ON r.id = i.room_id WHERE ";

    private final ReportQueryService reports;
    private final JdbcClient jdbc;
    private final AuditService audit;
    private final NamedParameterJdbcTemplate cursorJdbc;
    private final TransactionTemplate readOnlyTx;

    public ExportService(ReportQueryService reports, JdbcClient jdbc, AuditService audit, DataSource dataSource, PlatformTransactionManager txm) {
        this.reports = reports;
        this.jdbc = jdbc;
        this.audit = audit;
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setFetchSize(FETCH_SIZE); // with a transaction open, the PostgreSQL driver then reads through a cursor
        this.cursorJdbc = new NamedParameterJdbcTemplate(template);
        this.readOnlyTx = new TransactionTemplate(txm);
        this.readOnlyTx.setReadOnly(true);
    }

    public Prepared prepare(ReportFilter filter, Format format, boolean includeContact, AuthUser admin) {
        ReportScope scope = reports.scope(filter);
        long rows = jdbc.sql("SELECT count(*) FROM interviews i WHERE " + scope.where()).params(scope.params()).query(Long.class).single();
        if (rows > MAX_ROWS)
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "EXPORT_TOO_LARGE", "This export would have " + rows + " rows; the limit is " + MAX_ROWS
                    + ". Narrow the date range or add a filter (interviewer, room, status or position) and try again.");
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("kind", "interviews");
        details.put("format", format.name().toLowerCase(Locale.ROOT));
        details.put("rows", rows);
        details.put("includeContact", includeContact);
        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("from", filter.from().toString());
        filters.put("to", filter.to().toString());
        if (filter.interviewerId() != null) filters.put("interviewerId", filter.interviewerId().toString());
        if (filter.roomId() != null) filters.put("roomId", filter.roomId().toString());
        if (filter.status() != null && !filter.status().isBlank()) filters.put("status", filter.status());
        if (filter.position() != null && !filter.position().isBlank()) filters.put("position", filter.position());
        details.put("filters", filters);
        audit.record(AuditAction.EXPORT_CREATED, Actor.user(admin), "interviews", null, null, details);
        return new Prepared(scope, format, includeContact, rows, "interviews_" + filter.from() + "_to_" + filter.to() + "." + format.extension);
    }

    public static List<String> columns(boolean includeContact, ZoneId zone) {
        String tz = " (" + zone.getId() + ")";
        List<String> c = new ArrayList<>(List.of("Ref", "Candidate", "Position", "Interviewer", "Room"));
        if (includeContact) c.addAll(List.of("Phone", "Email"));
        c.addAll(List.of("Check-in" + tz, "Exit" + tz, "Duration (min)", "Status at exit", "Extensions used", "Overtime started" + tz, "Terminated",
                "Ack time (s)", "Exit type", "Current status"));
        return c;
    }

    /** Streams the file. Call after {@link #prepare}; the stream is flushed but not closed. */
    public void write(Prepared p, OutputStream out) throws IOException {
        try (ExportWriter w = p.format() == Format.XLSX ? new XlsxExportWriter(out) : new CsvExportWriter(out)) {
            w.header(columns(p.includeContact(), p.scope().zone()));
            String sql = """
                    SELECT i.public_ref, c.full_name, c.purged_at, c.phone, c.email, i.position, u.name AS interviewer, r.name AS room,
                           i.checked_in_at, i.exited_at, i.status_at_exit, i.extensions_used, i.overtime_started_at, i.terminated_at,
                           i.exit_type, i.status,
                           (SELECT EXTRACT(EPOCH FROM (a.acknowledged_at - a.opened_at))::float8 FROM overtime_alerts a
                             WHERE a.interview_id = i.id AND a.acknowledged_at IS NOT NULL ORDER BY a.cycle_no LIMIT 1) AS ack_s
                    """ + FROM_WHERE + p.scope().where() + " ORDER BY i.checked_in_at, i.id";
            ZoneId zone = p.scope().zone();
            readOnlyTx.executeWithoutResult(tx -> cursorJdbc.query(sql, p.scope().params(), (RowCallbackHandler) rs -> {
                try { w.row(row(rs, p.includeContact(), zone)); }
                catch (IOException e) { throw new UncheckedIOException(e); } // the client went away: stop reading, roll back
            }));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static List<Object> row(ResultSet rs, boolean contact, ZoneId zone) throws SQLException {
        boolean purged = rs.getObject("purged_at") != null || rs.getString("full_name") == null || rs.getString("full_name").isBlank();
        Instant in = Db.instant(rs, "checked_in_at"), out = Db.instant(rs, "exited_at");
        List<Object> r = new ArrayList<>();
        r.add(rs.getString("public_ref"));
        r.add(purged ? "Purged" : rs.getString("full_name"));
        r.add(rs.getString("position"));
        r.add(rs.getString("interviewer"));
        r.add(rs.getString("room"));
        if (contact) { r.add(purged ? null : rs.getString("phone")); r.add(purged ? null : rs.getString("email")); }
        r.add(local(in, zone));
        r.add(local(out, zone));
        r.add(out == null ? null : round1((out.toEpochMilli() - in.toEpochMilli()) / 60000.0));
        r.add(rs.getString("status_at_exit"));
        r.add(rs.getInt("extensions_used"));
        r.add(local(Db.instant(rs, "overtime_started_at"), zone));
        r.add(rs.getObject("terminated_at") != null ? "Yes" : "No");
        double ack = rs.getDouble("ack_s");
        if (rs.wasNull()) r.add(null);
        else r.add(round1(ack));
        r.add(rs.getString("exit_type"));
        r.add(rs.getString("status"));
        return r;
    }

    private static LocalDateTime local(Instant i, ZoneId zone) { return i == null ? null : LocalDateTime.ofInstant(i, zone); }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
}
