package com.coditas.visitortracker.room;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.audit.AuditService;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Module 02: interview rooms (admin CRUD) and the guard's dropdown with an "occupied" hint. */
@RestController
@RequestMapping("/api")
public class RoomController {
    private final JdbcClient jdbc;
    private final AuditService audit;

    public RoomController(JdbcClient jdbc, AuditService audit) { this.jdbc = jdbc; this.audit = audit; }

    public record RoomRequest(@NotBlank @Size(max = 80) String name, @Size(max = 200) String locationNote) {}

    private static final String SELECT = """
            SELECT r.id, r.name, r.location_note, r.active,
                   (SELECT count(*) FROM interviews i WHERE i.room_id = r.id AND i.status <> 'EXITED') AS occupied
            FROM rooms r
            """;

    private List<Map<String, Object>> rooms(String where) {
        return jdbc.sql(SELECT + where + " ORDER BY lower(r.name)").query((rs, n) -> Map.<String, Object>of(
                "id", rs.getObject("id", UUID.class), "name", rs.getString("name"),
                "locationNote", rs.getString("location_note") == null ? "" : rs.getString("location_note"),
                "active", rs.getBoolean("active"), "occupiedBy", rs.getInt("occupied"))).list();
    }

    @GetMapping("/admin/rooms")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> adminList() { return rooms(""); }

    @GetMapping("/lookups/rooms")
    @PreAuthorize("hasAnyRole('GUARD','ADMIN')")
    public List<Map<String, Object>> lookup() { return rooms("WHERE r.active"); }

    @PostMapping("/admin/rooms")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@Valid @RequestBody RoomRequest r, @AuthenticationPrincipal AuthUser admin) {
        UUID id;
        try {
            id = jdbc.sql("INSERT INTO rooms (name, location_note) VALUES (:n, :l) RETURNING id")
                    .param("n", r.name().trim()).param("l", r.locationNote()).query(UUID.class).single();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ROOM_EXISTS", "A room with that name already exists.");
        }
        audit.record(AuditAction.ROOM_CREATED, Actor.user(admin), "room", id, null, Map.of("name", r.name().trim()));
        return Map.of("id", id);
    }

    @PatchMapping("/admin/rooms/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Map<String, Object> update(@PathVariable UUID id, @Valid @RequestBody RoomRequest r, @AuthenticationPrincipal AuthUser admin) {
        try {
            int n = jdbc.sql("UPDATE rooms SET name=:n, location_note=:l, updated_at=now() WHERE id=:id")
                    .param("n", r.name().trim()).param("l", r.locationNote()).param("id", id).update();
            if (n == 0) throw ApiException.notFound("Room");
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("ROOM_EXISTS", "A room with that name already exists.");
        }
        audit.record(AuditAction.ROOM_UPDATED, Actor.user(admin), "room", id, null, Map.of("name", r.name().trim()));
        return Map.of("id", id);
    }

    private Map<String, Object> setActive(UUID id, boolean active, AuthUser admin) {
        int n = jdbc.sql("UPDATE rooms SET active=:a, updated_at=now() WHERE id=:id").param("a", active).param("id", id).update();
        if (n == 0) throw ApiException.notFound("Room");
        audit.record(active ? AuditAction.ROOM_ACTIVATED : AuditAction.ROOM_DEACTIVATED, Actor.user(admin), "room", id, null, null);
        return Map.of("id", id, "active", active);
    }

    @PostMapping("/admin/rooms/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Map<String, Object> deactivate(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) { return setActive(id, false, admin); }

    @PostMapping("/admin/rooms/{id}/activate")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Map<String, Object> activate(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) { return setActive(id, true, admin); }
}
