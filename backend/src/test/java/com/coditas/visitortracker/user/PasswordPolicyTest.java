package com.coditas.visitortracker.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordPolicyTest {
    private final PasswordPolicy policy = new PasswordPolicy();

    private void assertWeak(String pw, String email, String messagePart) {
        assertThatThrownBy(() -> policy.check(pw, email)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.code()).isEqualTo("WEAK_PASSWORD");
            assertThat(e.status().value()).isEqualTo(400);
            assertThat(e.getMessage()).containsIgnoringCase(messagePart);
        });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "short", "123456789", "abcdefghi"})
    void rejectsPasswordsShorterThanTen(String pw) { assertWeak(pw, "x@y.com", "10 characters"); }

    @Test
    void exactlyTenCharactersIsEnough() {
        assertThatCode(() -> policy.check("Abcdef-123", "someone@example.com")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"password123", "Password123", "PASSWORD1234", "1234567890", "QwertyUiop", "ChangeMe123", "admin12345"})
    void rejectsCommonPasswordsCaseInsensitively(String pw) { assertWeak(pw, "someone@example.com", "common"); }

    @Test
    void rejectsPasswordsContainingTheEmailName() {
        assertWeak("xx-sandeep.rao-xx", "Sandeep.Rao@example.com", "email name");
        assertWeak("SANDEEP.RAO!!2026", "sandeep.rao@example.com", "email name");
    }

    @Test
    void shortEmailNamesAreNotUsedForTheCheck() {
        // "bob" is only 3 characters: banning it would reject far too many good passwords
        assertThatCode(() -> policy.check("my-bob-password-9", "bob@example.com")).doesNotThrowAnyException();
    }

    @Test
    void nullOrMalformedEmailSkipsTheEmailRule() {
        assertThatCode(() -> policy.check("Perfectly-Fine-9", null)).doesNotThrowAnyException();
        assertThatCode(() -> policy.check("Perfectly-Fine-9", "not-an-email")).doesNotThrowAnyException();
    }

    @Test
    void rejectsRepetitivePasswords() {
        assertWeak("aaaaaaaaaaaa", "x@y.com", "repetitive");
        assertWeak("abababababab", "x@y.com", "repetitive");
        assertWeak("abcdabcdabcd", "x@y.com", "repetitive"); // only 4 distinct characters
        assertThatCode(() -> policy.check("abcdeabcdeab", "x@y.com")).doesNotThrowAnyException(); // 5 distinct is the limit
    }
}
