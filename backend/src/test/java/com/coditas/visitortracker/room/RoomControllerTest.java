package com.coditas.visitortracker.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.audit.AuditAction;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class RoomControllerTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    UserRow admin, guard, interviewer;

    @BeforeEach
    void users() {
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, UserRow u) {
        return b.with(authentication(authToken(u))).with(csrf());
    }

    private String json(String name, String note) { return "{\"name\":\"" + name + "\",\"locationNote\":" + (note == null ? "null" : "\"" + note + "\"") + "}"; }

    private UUID create(String name) throws Exception {
        String body = mvc.perform(as(post("/api/admin/rooms"), admin).contentType(MediaType.APPLICATION_JSON).content(json(name, "2nd floor")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    }

    @Test
    void createStoresTheRoomTrimmedAndAuditsIt() throws Exception {
        UUID id = create("  Room 1A ");
        assertThat(jdbc.sql("SELECT name FROM rooms WHERE id=:i").param("i", id).query(String.class).single()).isEqualTo("Room 1A");
        assertThat(jdbc.sql("SELECT active FROM rooms WHERE id=:i").param("i", id).query(Boolean.class).single()).isTrue();
        assertThat(auditCount(AuditAction.ROOM_CREATED)).isEqualTo(1);
        assertThat(audit(AuditAction.ROOM_CREATED).get(0)).containsEntry("entity_id", id.toString()).containsEntry("actor_user_id", admin.id());
    }

    @Test
    void duplicateNameIs409RoomExistsIgnoringCase() throws Exception {
        create("Room 1A");
        mvc.perform(as(post("/api/admin/rooms"), admin).contentType(MediaType.APPLICATION_JSON).content(json("ROOM 1a", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROOM_EXISTS"));
        assertThat(count("SELECT count(*) FROM rooms")).isEqualTo(1);
        assertThat(auditCount(AuditAction.ROOM_CREATED)).isEqualTo(1);
    }

    @Test
    void blankOrTooLongNamesAreRejected() throws Exception {
        mvc.perform(as(post("/api/admin/rooms"), admin).contentType(MediaType.APPLICATION_JSON).content(json("   ", null)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(as(post("/api/admin/rooms"), admin).contentType(MediaType.APPLICATION_JSON).content(json("x".repeat(81), null)))
                .andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM rooms")).isZero();
    }

    @Test
    void updateRenamesAndRejectsADuplicateOrUnknownRoom() throws Exception {
        UUID a = create("Room A");
        create("Room B");
        mvc.perform(as(patch("/api/admin/rooms/" + a), admin).contentType(MediaType.APPLICATION_JSON).content(json("Room A2", "ground floor")))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT name || '/' || location_note FROM rooms WHERE id=:i").param("i", a).query(String.class).single()).isEqualTo("Room A2/ground floor");
        assertThat(auditCount(AuditAction.ROOM_UPDATED)).isEqualTo(1);

        mvc.perform(as(patch("/api/admin/rooms/" + a), admin).contentType(MediaType.APPLICATION_JSON).content(json("room b", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROOM_EXISTS"));
        mvc.perform(as(patch("/api/admin/rooms/" + UUID.randomUUID()), admin).contentType(MediaType.APPLICATION_JSON).content(json("Whatever", null)))
                .andExpect(status().isNotFound());
        // renaming a room to its own name is not a duplicate
        mvc.perform(as(patch("/api/admin/rooms/" + a), admin).contentType(MediaType.APPLICATION_JSON).content(json("Room A2", null)))
                .andExpect(status().isOk());
    }

    @Test
    void deactivateAndActivateToggleTheRoomAndAreAudited() throws Exception {
        UUID id = create("Room 1A");
        mvc.perform(as(post("/api/admin/rooms/" + id + "/deactivate"), admin)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        assertThat(jdbc.sql("SELECT active FROM rooms WHERE id=:i").param("i", id).query(Boolean.class).single()).isFalse();
        mvc.perform(as(post("/api/admin/rooms/" + id + "/activate"), admin)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        assertThat(auditCount(AuditAction.ROOM_DEACTIVATED)).isEqualTo(1);
        assertThat(auditCount(AuditAction.ROOM_ACTIVATED)).isEqualTo(1);
        mvc.perform(as(post("/api/admin/rooms/" + UUID.randomUUID() + "/deactivate"), admin)).andExpect(status().isNotFound());
    }

    @Test
    void lookupListsOnlyActiveRoomsWithTheirOccupancyAndAdminListShowsAll() throws Exception {
        UUID busy = createRoom("Busy Room"), free = createRoom("Free Room"), off = createRoom("Closed Room");
        jdbc.sql("UPDATE rooms SET active=false WHERE id=:i").param("i", off).update();
        Interview a = checkIn(guard, interviewer, busy, 60);
        checkIn(guard, interviewer, busy, 60);
        commands.exit(checkIn(guard, interviewer, free, 60).id(), null, principal(guard)); // an exited visit does not occupy the room

        mvc.perform(as(get("/api/lookups/rooms"), guard)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Busy Room")).andExpect(jsonPath("$[0].occupiedBy").value(2))
                .andExpect(jsonPath("$[1].name").value("Free Room")).andExpect(jsonPath("$[1].occupiedBy").value(0))
                .andExpect(jsonPath("$[?(@.name=='Closed Room')]").isEmpty());

        mvc.perform(as(get("/api/admin/rooms"), admin)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));

        commands.exit(a.id(), null, principal(guard));
        mvc.perform(as(get("/api/lookups/rooms"), admin)).andExpect(jsonPath("$[0].occupiedBy").value(1));
    }

    @Test
    void nonAdminsAreForbiddenFromManagingRooms() throws Exception {
        UUID id = createRoom("Room 1A");
        for (UserRow u : new UserRow[]{guard, interviewer}) {
            mvc.perform(as(get("/api/admin/rooms"), u)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/rooms"), u).contentType(MediaType.APPLICATION_JSON).content(json("Hack", null))).andExpect(status().isForbidden());
            mvc.perform(as(patch("/api/admin/rooms/" + id), u).contentType(MediaType.APPLICATION_JSON).content(json("Hack", null))).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/rooms/" + id + "/deactivate"), u)).andExpect(status().isForbidden());
            mvc.perform(as(post("/api/admin/rooms/" + id + "/activate"), u)).andExpect(status().isForbidden());
        }
        mvc.perform(as(get("/api/lookups/rooms"), interviewer)).andExpect(status().isForbidden());
        assertThat(count("SELECT count(*) FROM rooms WHERE active")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT name FROM rooms").query(String.class).single()).isEqualTo("Room 1A");
    }
}
