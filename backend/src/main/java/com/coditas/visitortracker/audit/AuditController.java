package com.coditas.visitortracker.audit;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.Db;
import com.coditas.visitortracker.settings.SettingsService;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/audit")
@PreAuthorize("hasRole('ADMIN')")
public class AuditController {
    private final JdbcClient jdbc;
    private final SettingsService settings;
    private final AuditService audit;

    public AuditController(JdbcClient jdbc, SettingsService settings, AuditService audit) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
    }

    private record Q(String where, Map<String, Object> params) {}

    private Q query(LocalDate from, LocalDate to, UUID actorId, String action, UUID interviewId, String ref) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        Map<String, Object> p = new LinkedHashMap<>();
        var zone = settings.current().companyTimezone();
        if (from != null) { w.append(" AND a.occurred_at >= :from"); p.put("from", Db.ts(from.atStartOfDay(zone).toInstant())); }
        if (to != null) { w.append(" AND a.occurred_at < :to"); p.put("to", Db.ts(to.plusDays(1).atStartOfDay(zone).toInstant())); }
        if (actorId != null) { w.append(" AND a.actor_user_id = :actor"); p.put("actor", actorId); }
        List<String> actions = action == null ? List.of()
                : java.util.Arrays.stream(action.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
        if (!actions.isEmpty()) { // (an empty IN () list would be a SQL error, e.g. for action=",")
            w.append(" AND a.action IN (:actions)");
            p.put("actions", actions);
        }
        if (interviewId != null) { w.append(" AND a.interview_id = :iv"); p.put("iv", interviewId); }
        if (ref != null && !ref.isBlank()) { w.append(" AND i.public_ref ILIKE :ref"); p.put("ref", "%" + ref.trim() + "%"); }
        return new Q(w.toString(), p);
    }

    private static final String FROM = " FROM audit_log a LEFT JOIN interviews i ON i.id = a.interview_id";

    @GetMapping
    public Map<String, Object> search(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                      @RequestParam(required = false) UUID actorId, @RequestParam(required = false) String action,
                                      @RequestParam(required = false) UUID interviewId, @RequestParam(required = false) String ref,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        Q q = query(from, to, actorId, action, interviewId, ref);
        int sz = Math.min(Math.max(size, 1), 200);
        long total = jdbc.sql("SELECT count(*)" + FROM + q.where()).params(q.params()).query(Long.class).single();
        List<Map<String, Object>> items = jdbc.sql("""
                SELECT a.id, a.occurred_at, a.actor_type, a.actor_label, a.actor_role, a.action, a.entity_type, a.entity_id,
                       a.interview_id, i.public_ref, a.details::text AS details, a.ip
                """ + FROM + q.where() + " ORDER BY a.occurred_at DESC, a.id DESC LIMIT :lim OFFSET :off")
                .params(q.params()).param("lim", sz).param("off", (long) Math.max(page, 0) * sz)
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("occurredAt", Db.instant(rs, "occurred_at"));
                    m.put("actorType", rs.getString("actor_type"));
                    m.put("actor", rs.getString("actor_label"));
                    m.put("actorRole", rs.getString("actor_role"));
                    m.put("action", rs.getString("action"));
                    m.put("entityType", rs.getString("entity_type"));
                    m.put("entityId", rs.getString("entity_id"));
                    m.put("interviewId", Db.uuid(rs, "interview_id"));
                    m.put("interviewRef", rs.getString("public_ref"));
                    m.put("details", rs.getString("details"));
                    m.put("ip", rs.getString("ip"));
                    return m;
                }).list();
        return Map.of("items", items, "total", total, "page", page, "size", sz);
    }

    @GetMapping("/export")
    @Transactional
    public void export(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                       @RequestParam(required = false) UUID actorId, @RequestParam(required = false) String action,
                       @RequestParam(required = false) UUID interviewId, @RequestParam(required = false) String ref,
                       @AuthenticationPrincipal AuthUser admin, HttpServletResponse res) throws IOException {
        Q q = query(from, to, actorId, action, interviewId, ref);
        List<Object[]> rows = new ArrayList<>(jdbc.sql("""
                SELECT a.occurred_at, a.actor_label, a.actor_role, a.action, a.entity_type, a.entity_id, i.public_ref, a.details::text, a.ip
                """ + FROM + q.where() + " ORDER BY a.occurred_at DESC, a.id DESC LIMIT 50000")
                .params(q.params())
                .query((rs, n) -> new Object[]{Db.instant(rs, "occurred_at"), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9)}).list());
        audit.record(AuditAction.EXPORT_CREATED, Actor.user(admin), "audit_log", null, null, Map.of("kind", "audit", "rows", rows.size()));
        res.setContentType("text/csv; charset=UTF-8");
        res.setHeader("Content-Disposition", "attachment; filename=audit-log.csv");
        res.setHeader("Cache-Control", "no-store");
        try (PrintWriter w = res.getWriter(); CSVPrinter p = new CSVPrinter(w, CSVFormat.DEFAULT)) {
            w.write('﻿');
            p.printRecord("occurred_at", "actor", "role", "action", "entity_type", "entity_id", "interview_ref", "details", "ip");
            for (Object[] r : rows) {
                Object[] safe = new Object[r.length];
                for (int i = 0; i < r.length; i++) safe[i] = r[i] instanceof Instant t ? t.toString() : com.coditas.visitortracker.report.CsvSafe.cell(r[i]);
                p.printRecord(safe);
            }
        }
    }
}
