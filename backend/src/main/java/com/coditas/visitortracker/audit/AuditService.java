package com.coditas.visitortracker.audit;

import com.coditas.visitortracker.common.RequestContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the append-only audit log. Always joins the caller's transaction, so there is never a
 * change without an audit entry and never an entry for a rolled-back change.
 */
@Service
public class AuditService {
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public AuditService(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void record(AuditAction action, Actor actor, String entityType, Object entityId, UUID interviewId,
                       Map<String, Object> details) {
        String detailsJson = null;
        if (details != null && !details.isEmpty()) {
            try { detailsJson = json.writeValueAsString(details); } catch (JsonProcessingException e) { detailsJson = "{}"; }
        }
        RequestContext.Info ctx = RequestContext.get();
        jdbc.sql("""
                INSERT INTO audit_log (actor_type, actor_user_id, actor_role, actor_label, action, entity_type, entity_id,
                                       interview_id, details, ip, user_agent, request_id)
                VALUES (:atype, :auser, :arole, :alabel, :action, :etype, :eid, :iv, CAST(:details AS jsonb), :ip, :ua, :rid)
                """)
                .param("atype", actor.type())
                .param("auser", actor.userId())
                .param("arole", actor.role())
                .param("alabel", actor.label())
                .param("action", action.name())
                .param("etype", entityType)
                .param("eid", entityId == null ? null : entityId.toString())
                .param("iv", interviewId)
                .param("details", detailsJson)
                .param("ip", ctx == null ? null : ctx.ip())
                .param("ua", ctx == null ? null : ctx.userAgent())
                .param("rid", ctx == null ? null : ctx.requestId())
                .update();
    }

    public void interview(AuditAction action, Actor actor, UUID interviewId, Map<String, Object> details) {
        record(action, actor, "interview", interviewId, interviewId, details);
    }
}
