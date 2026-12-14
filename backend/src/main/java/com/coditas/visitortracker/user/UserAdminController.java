package com.coditas.visitortracker.user;

import com.coditas.visitortracker.audit.Actor;
import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class UserAdminController {
    private final UserRepository users;
    private final UserAdminService service;

    public UserAdminController(UserRepository users, UserAdminService service) { this.users = users; this.service = service; }

    static Map<String, Object> view(UserRow u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("name", u.name());
        m.put("email", u.email());
        m.put("phone", u.phone());
        m.put("role", u.role());
        m.put("active", u.active());
        m.put("locked", u.lockedAt(Instant.now()));
        m.put("mustChangePassword", u.mustChangePassword());
        m.put("lastLoginAt", u.lastLoginAt());
        m.put("createdAt", u.createdAt());
        m.put("version", u.version());
        return m;
    }

    public record CreateUser(@NotBlank @Size(max = 100) String name, @NotBlank @Email @Size(max = 200) String email,
                             @Size(max = 30) String phone, @NotNull Role role) {}
    public record UpdateUser(@NotBlank @Size(max = 100) String name, @Size(max = 30) String phone, @NotNull Role role) {}

    @GetMapping("/admin/users")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> list(@RequestParam(required = false) Role role, @RequestParam(required = false) Boolean active,
                                          @RequestParam(required = false) String q) {
        return users.search(role, active, q).stream().map(UserAdminController::view).toList();
    }

    @GetMapping("/admin/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> get(@PathVariable UUID id) {
        return view(users.findById(id).orElseThrow(() -> ApiException.notFound("User")));
    }

    @PostMapping("/admin/users")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@Valid @RequestBody CreateUser r, @AuthenticationPrincipal AuthUser admin) {
        return view(service.create(r.name(), r.email(), r.phone(), r.role(), Actor.user(admin), admin.id()));
    }

    @PatchMapping("/admin/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> update(@PathVariable UUID id, @Valid @RequestBody UpdateUser r, @AuthenticationPrincipal AuthUser admin) {
        return view(service.update(id, r.name(), r.phone(), r.role(), Actor.user(admin)));
    }

    @PostMapping("/admin/users/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> deactivate(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        service.deactivate(id, Actor.user(admin));
        return view(users.findById(id).orElseThrow());
    }

    @PostMapping("/admin/users/{id}/activate")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> activate(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        service.activate(id, Actor.user(admin));
        return view(users.findById(id).orElseThrow());
    }

    @PostMapping("/admin/users/{id}/unlock")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> unlock(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        service.unlock(id, Actor.user(admin));
        return view(users.findById(id).orElseThrow());
    }

    @PostMapping("/admin/users/{id}/resend-invite")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> resend(@PathVariable UUID id, @AuthenticationPrincipal AuthUser admin) {
        service.sendInvite(id, Actor.user(admin), true);
        return Map.of("sent", true);
    }

    /** Dropdown for the check-in form: only active interviewers, only id + name. */
    @GetMapping("/lookups/interviewers")
    @PreAuthorize("hasAnyRole('GUARD','ADMIN')")
    public List<Map<String, Object>> interviewers() {
        return users.search(Role.INTERVIEWER, true, null).stream()
                .map(u -> Map.<String, Object>of("id", u.id(), "name", u.name())).toList();
    }
}
