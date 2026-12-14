package com.coditas.visitortracker.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.coditas.visitortracker.audit.AuditAction;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/** Module 09 export: columns, privacy defaults, formula-injection guard, encoding, the row cap and the audit entry. */
class ExportControllerTest extends ReportTestBase {
    private MockHttpServletResponse download(String... kv) throws Exception {
        return getAs(admin, "/api/admin/exports/interviews", concat(DAY, kv)).andExpect(status().isOk()).andReturn().getResponse();
    }

    private static List<CSVRecord> csv(MockHttpServletResponse res) throws Exception {
        String body = res.getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).startsWith("﻿");
        return CSVFormat.DEFAULT.parse(new StringReader(body.substring(1))).getRecords();
    }

    private static int col(CSVRecord header, String startsWith) {
        for (int i = 0; i < header.size(); i++) if (header.get(i).startsWith(startsWith)) return i;
        throw new AssertionError("no column " + startsWith + " in " + header);
    }

    private static CSVRecord rowOf(List<CSVRecord> rows, String candidate) {
        return rows.stream().skip(1).filter(r -> r.get(1).equals(candidate)).findFirst().orElseThrow(() -> new AssertionError("no row for " + candidate));
    }

    // ---- CSV --------------------------------------------------------------------------------------------------------

    @Test
    void csvHasTheSpecifiedColumnsAndNoContactDetailsByDefault() throws Exception {
        seedGolden();
        MockHttpServletResponse res = download();
        assertThat(res.getContentType()).startsWith("text/csv").containsIgnoringCase("UTF-8");
        assertThat(res.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"interviews_2026-03-10_to_2026-03-10.csv\"");
        assertThat(res.getHeader("Cache-Control")).contains("no-store");
        assertThat(res.getHeader("X-Export-Rows")).isEqualTo("10");

        List<CSVRecord> rows = csv(res);
        assertThat(rows).hasSize(11); // header + 10, the interview of 11 March is not in
        assertThat(rows.get(0).toList()).containsExactly("Ref", "Candidate", "Position", "Interviewer", "Room", "Check-in (Asia/Kolkata)",
                "Exit (Asia/Kolkata)", "Duration (min)", "Status at exit", "Extensions used", "Overtime started (Asia/Kolkata)", "Terminated",
                "Ack time (s)", "Exit type", "Current status");
        String all = res.getContentAsString(StandardCharsets.UTF_8);
        assertThat(all).doesNotContain("mail.test").doesNotContain("9000000"); // no email, no phone
        assertThat(all.toLowerCase()).doesNotContain("id_proof").doesNotContain("photo");

        CSVRecord head = rows.get(0);
        CSVRecord three = rowOf(rows, "Cand Three");
        assertThat(three.get(col(head, "Position"))).isEqualTo("QA");
        assertThat(three.get(col(head, "Interviewer"))).isEqualTo("Ivy Interviewer");
        assertThat(three.get(col(head, "Room"))).isEqualTo("Room B");
        assertThat(three.get(col(head, "Check-in"))).isEqualTo("2026-03-10 12:00:00");   // company time, not UTC
        assertThat(three.get(col(head, "Exit ("))).isEqualTo("2026-03-10 13:00:00");
        assertThat(three.get(col(head, "Duration"))).isEqualTo("60.0");
        assertThat(three.get(col(head, "Status at exit"))).isEqualTo("OVERTIME");
        assertThat(three.get(col(head, "Extensions"))).isEqualTo("2");
        assertThat(three.get(col(head, "Overtime started"))).isEqualTo("2026-03-10 12:30:00");
        assertThat(three.get(col(head, "Terminated"))).isEqualTo("Yes");
        assertThat(three.get(col(head, "Ack time"))).isEqualTo("300.0");
        assertThat(three.get(col(head, "Exit type"))).isEqualTo("NORMAL");
        assertThat(three.get(col(head, "Current status"))).isEqualTo("EXITED");

        CSVRecord open = rowOf(rows, "Cand Nine");      // still inside: no exit, no duration, flagged by its current status
        assertThat(open.get(col(head, "Exit ("))).isEmpty();
        assertThat(open.get(col(head, "Duration"))).isEmpty();
        assertThat(open.get(col(head, "Exit type"))).isEmpty();
        assertThat(open.get(col(head, "Current status"))).isEqualTo("CHECKED_IN");
        assertThat(open.get(col(head, "Terminated"))).isEqualTo("No");

        assertThat(rowOf(rows, "Cand Six").get(col(head, "Exit type"))).isEqualTo("AUTO_CLOSED");
        assertThat(rowOf(rows, "Cand Six").get(col(head, "Ack time"))).isEqualTo("600.0");   // first acknowledged alert (cycle 2)
        assertThat(rows.stream().skip(1).map(r -> r.get(0)).distinct()).hasSize(10);        // refs are unique, they disambiguate equal names
    }

    @Test
    void contactDetailsAreAddedOnlyOnRequestAndAudited() throws Exception {
        seedGolden();
        List<CSVRecord> rows = csv(download("includeContact", "true"));
        CSVRecord head = rows.get(0);
        assertThat(head.toList()).contains("Phone", "Email");
        CSVRecord one = rowOf(rows, "Cand One");
        assertThat(one.get(col(head, "Phone"))).startsWith("9000000");
        assertThat(one.get(col(head, "Email"))).endsWith("@mail.test");
        // never the ID number or the photo, even when contact details are included
        assertThat(String.join(",", head.toList()).toLowerCase()).doesNotContain("id number").doesNotContain("id proof").doesNotContain("photo");

        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isEqualTo(1);
        assertThat(audit(AuditAction.EXPORT_CREATED).get(0).get("details").toString()).contains("\"includeContact\": true");
    }

    @Test
    void purgedCandidatesShowAsPurgedWithBlankContact() throws Exception {
        seedGolden();
        jdbc.sql("UPDATE candidates SET full_name = '', phone = NULL, email = NULL, purged_at = now() WHERE full_name = 'Cand One'").update();
        List<CSVRecord> rows = csv(download("includeContact", "true"));
        CSVRecord head = rows.get(0);
        CSVRecord purged = rows.stream().skip(1).filter(r -> r.get(1).equals("Purged")).findFirst().orElseThrow();
        assertThat(purged.get(col(head, "Phone"))).isEmpty();
        assertThat(purged.get(col(head, "Email"))).isEmpty();
        assertThat(purged.get(col(head, "Duration"))).isEqualTo("30.0"); // the statistics survive
    }

    @Test
    void formulaLookingTextArrivesAsText() throws Exception {
        seed("=HYPERLINK(\"http://evil.test\",\"click\")", ivy, roomA, "+SUM(1)", "2026-03-10 10:00+05:30", "2026-03-10 10:30+05:30", "NORMAL", false, null, null, 0, "EXITED");
        seed("-2+3", ivy, roomA, "@cmd", "2026-03-10 11:00+05:30", null, null, false, null, null, 0, "CHECKED_IN");
        seed("Zoë Müller – 山田", ivy, roomA, "Développeur", "2026-03-10 12:00+05:30", null, null, false, null, null, 0, "CHECKED_IN");
        List<CSVRecord> rows = csv(download());
        assertThat(rows.stream().skip(1).map(r -> r.get(1))).containsExactlyInAnyOrder("'=HYPERLINK(\"http://evil.test\",\"click\")", "'-2+3", "Zoë Müller – 山田");
        assertThat(rows.stream().skip(1).map(r -> r.get(2))).containsExactlyInAnyOrder("'+SUM(1)", "'@cmd", "Développeur");
        // and the raw bytes are UTF-8 (the BOM was checked in csv()): Excel shows the accents
        assertThat(new String(download().getContentAsByteArray(), StandardCharsets.UTF_8)).contains("Zoë Müller – 山田");
    }

    @Test
    void theExportRespectsEveryFilter() throws Exception {
        seedGolden();
        assertThat(csv(download("interviewerId", ivy.id().toString()))).hasSize(7);
        assertThat(csv(download("roomId", roomB.toString()))).hasSize(5);
        assertThat(csv(download("status", "EXITED"))).hasSize(10);
        assertThat(csv(download("position", "designer"))).hasSize(3);
        assertThat(csv(download("position", "designer", "interviewerId", oscar.id().toString()))).hasSize(1); // header only: the filters are ANDed
        assertThat(csv(getAs(admin, "/api/admin/exports/interviews", "from", "2026-03-10", "to", "2026-03-11").andReturn().getResponse())).hasSize(12);
    }

    // ---- XLSX -------------------------------------------------------------------------------------------------------

    @Test
    void xlsxHasTheSameRowsWithTypedCellsAndNoFormulas() throws Exception {
        seedGolden();
        seed("=1+1", ivy, roomA, "Dev", "2026-03-10 19:00+05:30", null, null, false, null, null, 0, "CHECKED_IN");
        MockHttpServletResponse res = download("format", "xlsx");
        assertThat(res.getContentType()).isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(res.getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"interviews_2026-03-10_to_2026-03-10.xlsx\"");
        assertThat(res.getHeader("Cache-Control")).contains("no-store");
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(res.getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(11);   // header + 11 interviews
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("Ref");
            org.apache.poi.ss.usermodel.Row three = null;
            for (int r = 1; r <= sheet.getLastRowNum(); r++) if (sheet.getRow(r).getCell(1).getStringCellValue().equals("Cand Three")) three = sheet.getRow(r);
            assertThat(three).isNotNull();
            assertThat(three.getCell(5).getCellType()).isEqualTo(CellType.NUMERIC);                           // a real date, sortable in Excel
            assertThat(three.getCell(5).getLocalDateTimeCellValue()).isEqualTo(LocalDateTime.of(2026, 3, 10, 12, 0));
            assertThat(three.getCell(7).getNumericCellValue()).isEqualTo(60.0);                               // duration is a number
            for (int r = 1; r <= sheet.getLastRowNum(); r++) for (org.apache.poi.ss.usermodel.Cell c : sheet.getRow(r)) assertThat(c.getCellType()).isNotEqualTo(CellType.FORMULA);
            boolean found = false;
            for (int r = 1; r <= sheet.getLastRowNum(); r++) if (sheet.getRow(r).getCell(1).getStringCellValue().equals("'=1+1")) found = true;
            assertThat(found).as("formula text is prefixed with a quote").isTrue();
        }
        assertThat(audit(AuditAction.EXPORT_CREATED).get(0).get("details").toString()).contains("\"format\": \"xlsx\"");
    }

    // ---- limits and refusals ----------------------------------------------------------------------------------------

    @Test
    void anExportOverTheRowCapIsRefusedBeforeAnyByteIsSentAndNotAudited() throws Exception {
        seedBulk(ExportService.MAX_ROWS + 1);
        getAs(admin, "/api/admin/exports/interviews", "from", "2026-03-01", "to", "2026-03-31").andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("EXPORT_TOO_LARGE")).andExpect(jsonPath("$.message").value(containsString("50001")))
                .andExpect(jsonPath("$.message").value(containsString("Narrow")));
        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isZero();
        // one row fewer is exactly the cap and goes through
        jdbc.sql("DELETE FROM interviews WHERE public_ref = 'BULK-1'").update();
        MockHttpServletResponse res = getAs(admin, "/api/admin/exports/interviews", "from", "2026-03-01", "to", "2026-03-31").andExpect(status().isOk()).andReturn().getResponse();
        assertThat(res.getHeader("X-Export-Rows")).isEqualTo("50000");
        assertThat(csv(res)).hasSize(50001);
        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isEqualTo(1);
    }

    @Test
    void everyExportIsAuditedWithWhoFiltersAndRowCount() throws Exception {
        seedGolden();
        download("interviewerId", ivy.id().toString(), "roomId", roomA.toString(), "status", "EXITED", "position", "java");
        Map<String, Object> row = audit(AuditAction.EXPORT_CREATED).get(0);
        assertThat(row.get("actor_label")).isEqualTo("Ada Admin");
        assertThat(row.get("actor_role")).isEqualTo("ADMIN");
        String d = row.get("details").toString();
        assertThat(d).contains("\"kind\": \"interviews\"").contains("\"rows\": 2").contains("\"includeContact\": false").contains("\"format\": \"csv\"")
                .contains("\"from\": \"2026-03-10\"").contains(ivy.id().toString()).contains(roomA.toString()).contains("\"status\": \"EXITED\"").contains("\"position\": \"java\"");
    }

    @Test
    void badRequestsAreRefusedWithJsonAndNotAudited() throws Exception {
        getAs(admin, "/api/admin/exports/interviews").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_REQUIRED"));
        getAs(admin, "/api/admin/exports/interviews", "from", "2026-03-10", "to", "2026-03-01").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_RANGE"));
        getAs(admin, "/api/admin/exports/interviews", "from", "2025-01-01", "to", "2026-06-01").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("RANGE_TOO_LONG"));
        getAs(admin, "/api/admin/exports/interviews", concat(DAY, "format", "pdf")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_FORMAT"));
        assertThat(auditCount(AuditAction.EXPORT_CREATED)).isZero();
    }

    @Test
    void anEmptyResultIsAFileWithJustTheHeader() throws Exception {
        List<CSVRecord> rows = csv(download());
        assertThat(rows).hasSize(1);
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(download("format", "xlsx").getContentAsByteArray()))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isZero();
        }
    }

    /** n finished interviews in March 2026, written with one INSERT ... SELECT (refs BULK-1 .. BULK-n). */
    void seedBulk(int n) {
        UUID cand = createCandidate("Bulk Candidate", null, null);
        jdbc.sql("""
                INSERT INTO interviews (public_ref, client_request_id, candidate_id, position, interviewer_id, room_id, checked_in_by, status,
                       allotted_minutes, max_extensions, extensions_used, deadline_at, checked_in_at, exited_at, exit_type, status_at_exit)
                SELECT 'BULK-' || g, gen_random_uuid(), :cand, 'Developer', :iv, :room, :guard, 'EXITED', 60, 2, g % 3, t + interval '60 minutes', t,
                       t + (20 + g % 40) * interval '1 minute', 'NORMAL', 'IN_INTERVIEW'
                FROM (SELECT g, timestamptz '2026-03-01 00:00+05:30' + (g % 30) * interval '1 day' + (g % 600) * interval '1 minute' AS t
                      FROM generate_series(1, :n) g) s
                """).param("cand", cand).param("iv", ivy.id()).param("room", roomA).param("guard", guard.id()).param("n", n).update();
    }
}
