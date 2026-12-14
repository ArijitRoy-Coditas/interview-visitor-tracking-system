package com.coditas.visitortracker.report;

import com.coditas.visitortracker.report.ReportQueryService.Breakdown;
import com.coditas.visitortracker.report.ReportQueryService.Dimension;
import com.coditas.visitortracker.report.ReportQueryService.ResponseTimes;
import com.coditas.visitortracker.report.ReportQueryService.Summary;
import com.coditas.visitortracker.report.ReportQueryService.TimeSeries;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Module 09 reports. All endpoints take the same filter parameters; from and to are required (validated in the service, one error code each). */
@RestController
@RequestMapping("/api/admin/reports")
@PreAuthorize("hasRole('ADMIN')")
public class ReportController {
    private final ReportQueryService reports;

    public ReportController(ReportQueryService reports) { this.reports = reports; }

    private static <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }

    private static ReportFilter filter(LocalDate from, LocalDate to, UUID interviewerId, UUID roomId, String status, String position) {
        return new ReportFilter(from, to, interviewerId, roomId, status, position);
    }

    @GetMapping("/summary")
    public ResponseEntity<Summary> summary(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                           @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                           @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.summary(filter(from, to, interviewerId, roomId, status, position)));
    }

    @GetMapping("/by-interviewer")
    public ResponseEntity<Breakdown> byInterviewer(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                                   @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                                   @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.breakdown(filter(from, to, interviewerId, roomId, status, position), Dimension.INTERVIEWER));
    }

    @GetMapping("/by-room")
    public ResponseEntity<Breakdown> byRoom(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                            @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                            @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.breakdown(filter(from, to, interviewerId, roomId, status, position), Dimension.ROOM));
    }

    @GetMapping("/by-position")
    public ResponseEntity<Breakdown> byPosition(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                                @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                                @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.breakdown(filter(from, to, interviewerId, roomId, status, position), Dimension.POSITION));
    }

    @GetMapping("/by-day")
    public ResponseEntity<TimeSeries> byDay(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                            @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                            @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.byDay(filter(from, to, interviewerId, roomId, status, position)));
    }

    @GetMapping("/response-times")
    public ResponseEntity<ResponseTimes> responseTimes(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                                       @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                                       @RequestParam(required = false) String status, @RequestParam(required = false) String position) {
        return ok(reports.responseTimes(filter(from, to, interviewerId, roomId, status, position)));
    }
}
