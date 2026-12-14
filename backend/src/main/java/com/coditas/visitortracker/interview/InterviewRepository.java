package com.coditas.visitortracker.interview;

import com.coditas.visitortracker.common.Db;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InterviewRepository {
    private final JdbcClient jdbc;

    public InterviewRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public static final RowMapper<Interview> MAPPER = (rs, n) -> new Interview(
            Db.uuid(rs, "id"), rs.getString("public_ref"), Db.uuid(rs, "candidate_id"), rs.getString("position"),
            Db.uuid(rs, "interviewer_id"), Db.uuid(rs, "room_id"), Db.uuid(rs, "checked_in_by"),
            InterviewStatus.valueOf(rs.getString("status")), rs.getInt("allotted_minutes"), rs.getInt("max_extensions"),
            rs.getInt("extensions_used"), rs.getInt("current_cycle_no"), Db.instant(rs, "deadline_at"),
            Db.instant(rs, "checked_in_at"), Db.instant(rs, "started_at"), Db.instant(rs, "overtime_started_at"),
            Db.instant(rs, "terminated_at"), Db.instant(rs, "exited_at"), Db.uuid(rs, "exited_by"), rs.getString("exit_type"),
            rs.getString("status_at_exit"), rs.getBoolean("exit_time_backdated"), rs.getBoolean("left_flag"),
            rs.getString("exit_note"), rs.getLong("version"));

    public Optional<Interview> find(UUID id) {
        return jdbc.sql("SELECT * FROM interviews WHERE id = :id").param("id", id).query(MAPPER).optional();
    }

    /** Locks the row for the rest of the transaction: every state change goes through this. */
    public Optional<Interview> lock(UUID id) {
        return jdbc.sql("SELECT * FROM interviews WHERE id = :id FOR UPDATE").param("id", id).query(MAPPER).optional();
    }

    public Optional<Interview> findByClientRequestId(UUID requestId) {
        return jdbc.sql("SELECT * FROM interviews WHERE client_request_id = :r").param("r", requestId).query(MAPPER).optional();
    }

    public String nextRef(LocalDate day) {
        int n = jdbc.sql("""
                INSERT INTO ref_counters (day, n) VALUES (:d, 1)
                ON CONFLICT (day) DO UPDATE SET n = ref_counters.n + 1 RETURNING n
                """).param("d", java.sql.Date.valueOf(day)).query(Integer.class).single();
        return "IV-%s-%04d".formatted(day.toString().replace("-", ""), n);
    }

    public UUID insert(String ref, UUID clientRequestId, UUID candidateId, String position, UUID interviewerId, UUID roomId,
                       UUID guardId, boolean noticeAck, int allotted, int maxExt, Instant checkedInAt, Instant deadline) {
        return jdbc.sql("""
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by,
                                        notice_acknowledged, status, allotted_minutes, max_extensions, checked_in_at, deadline_at)
                VALUES (:ref, :req, :cand, :pos, :iv, :room, :guard, :notice, 'CHECKED_IN', :allot, :maxext, :cin, :dl) RETURNING id
                """).param("ref", ref).param("req", clientRequestId).param("cand", candidateId).param("pos", position)
                .param("iv", interviewerId).param("room", roomId).param("guard", guardId).param("notice", noticeAck)
                .param("allot", allotted).param("maxext", maxExt).param("cin", Db.ts(checkedInAt)).param("dl", Db.ts(deadline))
                .query(UUID.class).single();
    }

    public void markStarted(UUID id, Instant now) {
        jdbc.sql("UPDATE interviews SET status='IN_INTERVIEW', started_at=:t, updated_at=now(), version=version+1 WHERE id=:id")
                .param("t", Db.ts(now)).param("id", id).update();
    }

    public void markOvertime(UUID id, Instant overtimeStartedIfFirst) {
        jdbc.sql("""
                UPDATE interviews SET status='OVERTIME', overtime_started_at = COALESCE(overtime_started_at, :t),
                       updated_at=now(), version=version+1 WHERE id=:id
                """).param("t", Db.ts(overtimeStartedIfFirst)).param("id", id).update();
    }

    public void markTerminated(UUID id, Instant now) {
        jdbc.sql("""
                UPDATE interviews SET status='TERMINATED', terminated_at=:t,
                       overtime_started_at = COALESCE(overtime_started_at, :t), updated_at=now(), version=version+1 WHERE id=:id
                """).param("t", Db.ts(now)).param("id", id).update();
    }

    public void markExtended(UUID id, Instant newDeadline) {
        jdbc.sql("""
                UPDATE interviews SET status='EXTENDED', extensions_used = extensions_used + 1, current_cycle_no = current_cycle_no + 1,
                       deadline_at=:d, updated_at=now(), version=version+1 WHERE id=:id
                """).param("d", Db.ts(newDeadline)).param("id", id).update();
    }

    public void markExited(UUID id, Instant at, UUID by, String exitType, String statusAtExit, boolean backdated, String note) {
        jdbc.sql("""
                UPDATE interviews SET status='EXITED', exited_at=:t, exited_by=:by, exit_type=:et, status_at_exit=:sae,
                       exit_time_backdated=:bd, exit_note=:note, updated_at=now(), version=version+1 WHERE id=:id
                """).param("t", Db.ts(at)).param("by", by).param("et", exitType).param("sae", statusAtExit)
                .param("bd", backdated).param("note", note).param("id", id).update();
    }

    public void setLeftFlag(UUID id) {
        jdbc.sql("UPDATE interviews SET left_flag=true, updated_at=now(), version=version+1 WHERE id=:id").param("id", id).update();
    }

    public List<UUID> openIdsCheckedInBefore(Instant boundary) {
        return jdbc.sql("SELECT id FROM interviews WHERE status <> 'EXITED' AND checked_in_at <= :b").param("b", Db.ts(boundary)).query(UUID.class).list();
    }
}
