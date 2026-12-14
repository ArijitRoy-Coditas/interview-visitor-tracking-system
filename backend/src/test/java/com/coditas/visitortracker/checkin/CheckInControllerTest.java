package com.coditas.visitortracker.checkin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.support.IntegrationTestBase;
import com.coditas.visitortracker.support.TestImages;
import com.coditas.visitortracker.user.Role;
import com.coditas.visitortracker.user.UserRow;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

/** The multipart HTTP contract: part "data" (JSON) + part "photo", roles, error codes, and photo download rules. */
class CheckInControllerTest extends IntegrationTestBase {
    @Autowired MockMvc mvc;
    UserRow guard, interviewer, otherInterviewer, admin;
    UUID room;

    @BeforeEach
    void setUp() {
        guard = createUser(Role.GUARD, "Gary Guard", "gary.guard@example.com");
        interviewer = createUser(Role.INTERVIEWER, "Ivy Interviewer", "ivy.iv@example.com");
        otherInterviewer = createUser(Role.INTERVIEWER, "Oscar Other", "oscar.other@example.com");
        admin = createUser(Role.ADMIN, "Ada Admin", "ada.min@example.com");
        room = createRoom("Room 1A");
    }

    private String json(String name, String phone, String email) {
        return """
                {"clientRequestId":"%s","fullName":"%s","phone":"%s","email":"%s","idProofType":"PASSPORT","idProofNumber":"P1234567",
                 "position":"QA Engineer","interviewerId":"%s","roomId":"%s","allottedMinutes":45,"confirmRoomConflict":false,"noticeAcknowledged":true}
                """.formatted(UUID.randomUUID(), name, phone, email, interviewer.id(), room);
    }

    private MockMultipartHttpServletRequestBuilder post(UserRow as, String data, String contentType, byte[] photo) {
        MockMultipartHttpServletRequestBuilder b = multipart("/api/guard/check-ins");
        b.file(new MockMultipartFile("data", "data.json", "application/json", data.getBytes()));
        if (photo != null) b.file(new MockMultipartFile("photo", "photo", contentType, photo));
        b.with(authentication(authToken(as))).with(csrf());
        return b;
    }

    @Test
    void guardCheckInReturnsTheCardAndNeverTheIdNumberOrContactDetails() throws Exception {
        String body = mvc.perform(post(guard, json("Asha Verma", "+91 98765 43210", "asha@example.com"), "image/png", TestImages.png(400, 300)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CHECKED_IN"))
                .andExpect(jsonPath("$.candidateName").value("Asha Verma"))
                .andExpect(jsonPath("$.allottedMinutes").value(45))
                .andExpect(jsonPath("$.roomName").value("Room 1A"))
                .andExpect(jsonPath("$.interviewerName").value("Ivy Interviewer"))
                .andExpect(jsonPath("$.ref").value(org.hamcrest.Matchers.matchesPattern("IV-\\d{8}-0001")))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("P1234567").doesNotContain("98765").doesNotContain("asha@example.com");
    }

    @Test
    void aWebpPhotoIsAcceptedAndServedBackAsJpeg() throws Exception {
        String body = mvc.perform(post(guard, json("Asha Verma", "9876543210", "asha@example.com"), "image/webp", TestImages.resource("photo-lossy-200x150.webp")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1");
        byte[] served = mvc.perform(get("/api/interviews/" + id + "/photo").with(authentication(authToken(guard))))
                .andExpect(status().isOk()).andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(served[0] & 0xFF).isEqualTo(0xFF);
        assertThat(served[1] & 0xFF).isEqualTo(0xD8);
        assertThat(TestImages.contains(served, "WEBP")).isFalse();
    }

    @Test
    void photoDownloadIsPrivateAndOnlyForThoseAllowedToSeeTheInterview() throws Exception {
        String body = mvc.perform(post(guard, json("Asha Verma", "9876543210", "asha@example.com"), "image/jpeg", TestImages.jpeg(300, 300)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String url = "/api/interviews/" + body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1") + "/photo";

        mvc.perform(get(url).with(authentication(authToken(guard)))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("private")));
        mvc.perform(get(url).with(authentication(authToken(interviewer)))).andExpect(status().isOk());
        mvc.perform(get(url).with(authentication(authToken(admin)))).andExpect(status().isOk());
        mvc.perform(get(url).with(authentication(authToken(otherInterviewer)))).andExpect(status().isNotFound());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
    }

    @Test
    void onlyGuardsMayCheckIn() throws Exception {
        for (UserRow u : new UserRow[]{interviewer, admin}) {
            mvc.perform(post(u, json("Asha Verma", "9876543210", "asha@example.com"), "image/png", TestImages.png(200, 200)))
                    .andExpect(status().isForbidden());
        }
        assertThat(count("SELECT count(*) FROM interviews")).isZero();
    }

    @Test
    void missingPhotoPartIs400() throws Exception {
        mvc.perform(post(guard, json("Asha Verma", "9876543210", "asha@example.com"), null, null)).andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM candidates")).isZero();
    }

    @Test
    void invalidFieldsGive400WithPerFieldMessages() throws Exception {
        mvc.perform(post(guard, json("A", "9876543210", "not-an-email"), "image/png", TestImages.png(200, 200)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.fullName").exists()).andExpect(jsonPath("$.fields.email").exists());
        mvc.perform(post(guard, "{broken json", "image/png", TestImages.png(200, 200))).andExpect(status().isBadRequest());
    }

    @Test
    void errorsFromTheServiceKeepTheirStatusAndCode() throws Exception {
        mvc.perform(post(guard, json("Asha Verma", "9876543210", "asha@example.com"), "image/png", TestImages.png(200, 200))).andExpect(status().isCreated());
        mvc.perform(post(guard, json("Asha Again", "9876543210", "other@example.com"), "image/png", TestImages.png(200, 200)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_CANDIDATE"));
        mvc.perform(post(guard, json("Bina Rao", "9123456789", "bina@example.com"), "image/png", TestImages.png(200, 200)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROOM_OCCUPIED"));
        String free = createRoom("Room 2B").toString();
        mvc.perform(post(guard, json("Cara Das", "9123456780", "cara@example.com").replace(room.toString(), free), "image/gif", TestImages.write(TestImages.picture(100, 100, false), "gif")))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("PHOTO_TYPE"));
        byte[] big = new byte[3 * 1024 * 1024 + 10];
        big[0] = (byte) 0xFF; big[1] = (byte) 0xD8; big[2] = (byte) 0xFF;
        mvc.perform(post(guard, json("Dev Rao", "9123456781", "dev@example.com").replace(room.toString(), free), "image/jpeg", big))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("PHOTO_TOO_LARGE"));
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
    }

    @Test
    void theSameClientRequestIdReturnsTheSameInterview() throws Exception {
        String data = json("Asha Verma", "9876543210", "asha@example.com");
        String first = mvc.perform(post(guard, data, "image/png", TestImages.png(200, 200))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = mvc.perform(post(guard, data, "image/png", TestImages.png(200, 200))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(second.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1")).isEqualTo(first.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
        assertThat(count("SELECT count(*) FROM interviews")).isEqualTo(1);
    }
}
