package com.coditas.visitortracker.report;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.report.ExportService.Format;
import com.coditas.visitortracker.report.ExportService.Prepared;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/exports")
@PreAuthorize("hasRole('ADMIN')")
public class ExportController {
    private final ExportService exports;

    public ExportController(ExportService exports) { this.exports = exports; }

    /** A download. Every refusal (bad range, too many rows) happens before the first byte, so the client gets a normal JSON error. */
    @GetMapping("/interviews")
    public void interviews(@RequestParam(defaultValue = "csv") String format, @RequestParam(defaultValue = "false") boolean includeContact,
                           @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                           @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                           @RequestParam(required = false) String status, @RequestParam(required = false) String position,
                           @AuthenticationPrincipal AuthUser admin, HttpServletResponse res) throws IOException {
        Prepared p = exports.prepare(new ReportFilter(from, to, interviewerId, roomId, status, position), Format.parse(format), includeContact, admin);
        res.setContentType(p.format().contentType);
        res.setHeader("Content-Disposition", "attachment; filename=\"" + p.filename() + "\"");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("X-Export-Rows", String.valueOf(p.rows()));
        exports.write(p, res.getOutputStream());
    }
}
