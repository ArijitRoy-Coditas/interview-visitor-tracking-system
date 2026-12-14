package com.coditas.visitortracker.user;

import com.coditas.visitortracker.common.Db;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {
    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    static final RowMapper<UserRow> MAPPER = (rs, n) -> new UserRow(
            Db.uuid(rs, "id"), rs.getString("name"), rs.getString("email"), rs.getString("phone"),
            Role.valueOf(rs.getString("role")), rs.getString("password_hash"), rs.getBoolean("active"),
            rs.getBoolean("must_change_password"), rs.getInt("failed_attempts"), Db.instant(rs, "locked_until"),
            Db.instant(rs, "last_login_at"), Db.instant(rs, "created_at"), rs.getLong("version"));

    public Optional<UserRow> findByEmail(String email) {
        return jdbc.sql("SELECT * FROM users WHERE lower(email) = lower(:e)").param("e", email.trim()).query(MAPPER).optional();
    }

    public Optional<UserRow> findById(UUID id) {
        return jdbc.sql("SELECT * FROM users WHERE id = :id").param("id", id).query(MAPPER).optional();
    }

    public List<UserRow> search(Role role, Boolean active, String q) {
        StringBuilder sql = new StringBuilder("SELECT * FROM users WHERE 1=1");
        Map<String, Object> p = new LinkedHashMap<>();
        if (role != null) { sql.append(" AND role = :role"); p.put("role", role.name()); }
        if (active != null) { sql.append(" AND active = :active"); p.put("active", active); }
        if (q != null && !q.isBlank()) { sql.append(" AND (name ILIKE :q OR email ILIKE :q)"); p.put("q", "%" + q.trim() + "%"); }
        sql.append(" ORDER BY name");
        return jdbc.sql(sql.toString()).params(p).query(MAPPER).list();
    }

    public UUID insert(String name, String email, String phone, Role role, String hash, UUID createdBy) {
        return jdbc.sql("""
                INSERT INTO users (name, email, phone, role, password_hash, must_change_password, created_by)
                VALUES (:n, :e, :p, :r, :h, true, :c) RETURNING id
                """).param("n", name).param("e", email.trim().toLowerCase()).param("p", phone).param("r", role.name())
                .param("h", hash).param("c", createdBy).query(UUID.class).single();
    }

    public void updateProfile(UUID id, String name, String phone, Role role) {
        jdbc.sql("UPDATE users SET name=:n, phone=:p, role=:r, updated_at=now(), version=version+1 WHERE id=:id")
                .param("n", name).param("p", phone).param("r", role.name()).param("id", id).update();
    }

    public void setActive(UUID id, boolean active) {
        jdbc.sql("UPDATE users SET active=:a, updated_at=now(), version=version+1 WHERE id=:id").param("a", active).param("id", id).update();
    }

    public void setPassword(UUID id, String hash, boolean mustChange) {
        jdbc.sql("""
                UPDATE users SET password_hash=:h, must_change_password=:m, failed_attempts=0, locked_until=NULL,
                                 updated_at=now(), version=version+1 WHERE id=:id
                """).param("h", hash).param("m", mustChange).param("id", id).update();
    }

    /** Increments and returns the failed-attempt counter. Runs in its own auto-commit so it survives a rollback. */
    public int recordFailure(UUID id) {
        return jdbc.sql("UPDATE users SET failed_attempts = failed_attempts + 1 WHERE id=:id RETURNING failed_attempts")
                .param("id", id).query(Integer.class).single();
    }

    public void lock(UUID id, Instant until) {
        jdbc.sql("UPDATE users SET locked_until=:u, failed_attempts=0 WHERE id=:id").param("u", Db.ts(until)).param("id", id).update();
    }

    public void loginSucceeded(UUID id, Instant at) {
        jdbc.sql("UPDATE users SET failed_attempts=0, locked_until=NULL, last_login_at=:t WHERE id=:id")
                .param("t", Db.ts(at)).param("id", id).update();
    }

    public void unlock(UUID id) {
        jdbc.sql("UPDATE users SET failed_attempts=0, locked_until=NULL WHERE id=:id").param("id", id).update();
    }

    public int countActiveAdminsExcept(UUID id) {
        return jdbc.sql("SELECT count(*) FROM users WHERE role='ADMIN' AND active AND id <> :id").param("id", id).query(Integer.class).single();
    }

    public long count() { return jdbc.sql("SELECT count(*) FROM users").query(Long.class).single(); }

    public List<String> activeAdminEmails() {
        return new ArrayList<>(jdbc.sql("SELECT email FROM users WHERE role='ADMIN' AND active ORDER BY email").query(String.class).list());
    }
}
