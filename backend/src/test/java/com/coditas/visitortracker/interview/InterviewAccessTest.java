package com.coditas.visitortracker.interview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.user.Role;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class InterviewAccessTest {
    final InterviewRepository repo = mock(InterviewRepository.class);
    final InterviewAccess access = new InterviewAccess(repo);
    final UUID ivOwner = UUID.randomUUID();

    private Interview iv(InterviewStatus st) {
        return new Interview(UUID.randomUUID(), "IV-1", UUID.randomUUID(), "Dev", ivOwner, UUID.randomUUID(), UUID.randomUUID(), st, 60, 2, 0, 0,
                Instant.now(), Instant.now(), null, null, null, null, null, null, null, false, false, null, 0);
    }

    private static AuthUser user(Role r, UUID id) { return new AuthUser(id, "n", "e@x.com", r, false); }

    @Test
    void adminSeesEverythingIncludingExited() {
        for (InterviewStatus st : InterviewStatus.values())
            assertThat(access.canView(iv(st), user(Role.ADMIN, UUID.randomUUID()))).as(st.name()).isTrue();
    }

    @Test
    void guardSeesOnlyInterviewsThatAreNotExited() {
        for (InterviewStatus st : InterviewStatus.values())
            assertThat(access.canView(iv(st), user(Role.GUARD, UUID.randomUUID()))).as(st.name()).isEqualTo(st != InterviewStatus.EXITED);
    }

    @Test
    void interviewerSeesOnlyTheirOwnInAnyStatus() {
        for (InterviewStatus st : InterviewStatus.values()) {
            assertThat(access.canView(iv(st), user(Role.INTERVIEWER, ivOwner))).as("own " + st).isTrue();
            assertThat(access.canView(iv(st), user(Role.INTERVIEWER, UUID.randomUUID()))).as("other " + st).isFalse();
        }
    }

    @Test
    void forbiddenAndMissingLookExactlyTheSame() {
        Interview exited = iv(InterviewStatus.EXITED), mine = iv(InterviewStatus.IN_INTERVIEW);
        when(repo.find(exited.id())).thenReturn(Optional.of(exited));
        when(repo.find(mine.id())).thenReturn(Optional.of(mine));
        UUID missing = UUID.randomUUID();
        when(repo.find(missing)).thenReturn(Optional.empty());

        AuthUser guard = user(Role.GUARD, UUID.randomUUID());
        ApiException forbidden = catchApi(() -> access.require(exited.id(), guard));
        ApiException absent = catchApi(() -> access.require(missing, guard));
        for (ApiException e : new ApiException[]{forbidden, absent}) {
            assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e.code()).isEqualTo("NOT_FOUND");
        }
        assertThat(forbidden.getMessage()).isEqualTo(absent.getMessage());
        assertThat(catchApi(() -> access.require(mine.id(), user(Role.INTERVIEWER, UUID.randomUUID()))).status()).isEqualTo(HttpStatus.NOT_FOUND);

        assertThat(access.require(mine.id(), user(Role.INTERVIEWER, ivOwner))).isSameAs(mine);
        assertThat(access.require(exited.id(), user(Role.ADMIN, UUID.randomUUID()))).isSameAs(exited);
        assertThatThrownBy(() -> access.require(exited.id(), guard)).isInstanceOf(ApiException.class);
    }

    private static ApiException catchApi(Runnable r) {
        try { r.run(); } catch (ApiException e) { return e; }
        throw new AssertionError("expected ApiException");
    }
}
