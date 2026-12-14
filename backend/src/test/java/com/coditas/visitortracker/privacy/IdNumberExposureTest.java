package com.coditas.visitortracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * "The full ID number may only be revealed through the audited endpoint." The only way to get a number out of its encrypted
 * column is {@code FieldEncryptor.decrypt}, so this scans the production sources: nothing but the encryptor itself and
 * {@code PrivacyAdminController} (which writes the ID_NUMBER_VIEWED audit entry first) may call it.
 */
class IdNumberExposureTest {
    private static final Path MAIN = Path.of("src/main/java");

    @Test
    void onlyThePrivacyControllerDecryptsAnIdNumber() throws IOException {
        List<String> callers;
        try (Stream<Path> files = Files.walk(MAIN)) {
            callers = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try { return Files.readString(p).matches("(?s).*\\.decrypt\\s*\\(.*"); } catch (IOException e) { throw new RuntimeException(e); }
            }).map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertThat(callers).containsExactly("PrivacyAdminController.java");
    }

    @Test
    void theRevealEndpointWritesTheAuditEntryBeforeTheNumberIsReturned() throws IOException {
        String src = Files.readString(MAIN.resolve("com/coditas/visitortracker/privacy/PrivacyAdminController.java"));
        int decrypt = src.indexOf("encryptor.decrypt(");
        int auditAt = src.indexOf("AuditAction.ID_NUMBER_VIEWED");
        int returned = src.indexOf("out.put(\"idNumber\"");
        assertThat(decrypt).isPositive();
        assertThat(auditAt).isGreaterThan(decrypt).isLessThan(returned);
    }

    @Test
    void theEncryptedColumnIsNeverSelectedOutsideThePrivacyAndCheckInCode() throws IOException {
        List<String> users;
        try (Stream<Path> files = Files.walk(MAIN)) {
            users = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try { return Files.readString(p).contains("id_proof_number_enc"); } catch (IOException e) { throw new RuntimeException(e); }
            }).map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertThat(users).containsExactly("CheckInService.java", "PrivacyAdminController.java", "RetentionService.java");
    }
}
