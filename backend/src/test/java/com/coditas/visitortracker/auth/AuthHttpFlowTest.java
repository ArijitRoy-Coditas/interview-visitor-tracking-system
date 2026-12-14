package com.coditas.visitortracker.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/** The real filter chain over MockMvc: login -> session cookie -> /me, the forced password change gate and the role rules. */
class AuthHttpFlowTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;

    private ResultActions loginRaw(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
    }

    private Cookie login(String email, String password) throws Exception {
        MvcResult r = loginRaw(email, password).andExpect(status().isOk()).andReturn();
        Cookie c = r.getResponse().getCookie("VTSESSION");
        assertThat(c).as("session cookie").isNotNull();
        assertThat(c.isHttpOnly()).isTrue();
        return c;
    }

    @Test
    void loginThenMeReturnsTheUserAndNeverThePasswordHash() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        Cookie session = login(g.email(), PASSWORD);
        mvc.perform(get("/api/auth/me").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("gary.guard@example.com"))
                .andExpect(jsonPath("$.role").value("GUARD"))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void meWithoutASessionIs401() throws Exception {
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void wrongPasswordAndUnknownUserGiveTheSameBody_andFiveFailuresLockWith423() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        String wrong = loginRaw(g.email(), "bad-password-1").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("LOGIN_FAILED")).andReturn().getResponse().getContentAsString();
        String unknown = loginRaw("nobody@example.com", "bad-password-1").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("LOGIN_FAILED")).andReturn().getResponse().getContentAsString();
        assertThat(strip(unknown)).isEqualTo(strip(wrong));

        for (int i = 0; i < 4; i++) loginRaw(g.email(), "bad-password-1").andExpect(status().isUnauthorized());
        loginRaw(g.email(), PASSWORD).andExpect(status().isLocked()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
    }

    private static String strip(String json) { return json.replaceAll("\"traceId\":\"[^\"]*\"", ""); }

    @Test
    void loginWithoutCsrfTokenIsRejected() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + g.email() + "\",\"password\":\"" + PASSWORD + "\"}")).andExpect(status().isForbidden());
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        Cookie session = login(g.email(), PASSWORD);
        mvc.perform(post("/api/auth/logout").with(csrf()).cookie(session)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aUserWhoMustChangeThePasswordIsBlockedEverywhereExceptAuthUntilTheyDo() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com", PASSWORD, true);
        Cookie session = login(g.email(), PASSWORD);

        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(true));
        mvc.perform(get("/api/lookups/rooms").cookie(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mvc.perform(get("/api/settings/public").cookie(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        // a wrong current password does not lift the gate
        mvc.perform(post("/api/auth/change-password").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"wrong\",\"newPassword\":\"Brand-New-Pass-77\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));
        mvc.perform(get("/api/lookups/rooms").cookie(session)).andExpect(status().isForbidden());

        mvc.perform(post("/api/auth/change-password").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Brand-New-Pass-77\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mustChangePassword").value(false));

        mvc.perform(get("/api/lookups/rooms").cookie(session)).andExpect(status().isOk());
        loginRaw(g.email(), "Brand-New-Pass-77").andExpect(status().isOk());
    }

    @Test
    void roleRulesAreEnforcedOnTheUrlLevel() throws Exception {
        UserRow guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        UserRow interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        UserRow admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        Cookie g = login(guard.email(), PASSWORD), i = login(interviewer.email(), PASSWORD), a = login(admin.email(), PASSWORD);

        for (String adminUrl : new String[]{"/api/admin/users", "/api/admin/settings", "/api/admin/rooms", "/api/admin/emails", "/api/admin/audit"}) {
            mvc.perform(get(adminUrl).cookie(g)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mvc.perform(get(adminUrl).cookie(i)).andExpect(status().isForbidden());
            mvc.perform(get(adminUrl)).andExpect(status().isUnauthorized());
            mvc.perform(get(adminUrl).cookie(a)).andExpect(status().isOk());
        }
        // guard-only area
        mvc.perform(post("/api/guard/check-ins").with(csrf()).cookie(i).contentType(MediaType.MULTIPART_FORM_DATA)).andExpect(status().isForbidden());
        // lookups: guard and admin yes, interviewer no
        mvc.perform(get("/api/lookups/rooms").cookie(g)).andExpect(status().isOk());
        mvc.perform(get("/api/lookups/rooms").cookie(i)).andExpect(status().isForbidden());
        mvc.perform(get("/api/lookups/interviewers").cookie(i)).andExpect(status().isForbidden());
        mvc.perform(get("/api/lookups/interviewers").cookie(g)).andExpect(status().isOk());
    }

    @Test
    void deactivatedUsersSessionStopsWorkingOnTheNextRequest() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        UserRow admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        Cookie gs = login(g.email(), PASSWORD), as = login(admin.email(), PASSWORD);
        mvc.perform(get("/api/auth/me").cookie(gs)).andExpect(status().isOk());
        mvc.perform(post("/api/admin/users/" + g.id() + "/deactivate").with(csrf()).cookie(as)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(gs)).andExpect(status().isUnauthorized());
        loginRaw(g.email(), PASSWORD).andExpect(status().isUnauthorized());
    }

    @Test
    void forgotPasswordAnswersTheSameForKnownAndUnknownEmails() throws Exception {
        UserRow g = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        String known = mvc.perform(post("/api/auth/forgot-password").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + g.email() + "\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(post("/api/auth/forgot-password").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"nobody@example.com\"}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(unknown).isEqualTo(known);
        assertThat(count("SELECT count(*) FROM email_outbox")).isEqualTo(1);
    }
}
