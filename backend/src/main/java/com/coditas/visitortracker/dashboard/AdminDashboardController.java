package com.coditas.visitortracker.dashboard;

import com.coditas.visitortracker.dashboard.AdminInterviewService.Detail;
import com.coditas.visitortracker.dashboard.AdminInterviewService.Filter;
import com.coditas.visitortracker.dashboard.AdminInterviewService.Kpis;
import com.coditas.visitortracker.dashboard.AdminInterviewService.Page;
import com.coditas.visitortracker.dashboard.AdminInterviewService.ReviewItem;
import com.coditas.visitortracker.interview.InterviewCard;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Module 08, Admin side: KPI tiles, the filterable table, needs-review and the detail drawer. Admin only (also enforced by SecurityConfig). */
@RestController
@PreAuthorize("hasRole('ADMIN')")
public class AdminDashboardController {
    private final AdminInterviewService service;

    public AdminDashboardController(AdminInterviewService service) { this.service = service; }

    @GetMapping("/api/admin/dashboard")
    public Kpis dashboard() { return service.kpis(); }

    /** from/to are check-in dates in the company time zone (inclusive); status is a comma-separated list; sort is "field,asc|desc". */
    @GetMapping("/api/admin/interviews")
    public Page<InterviewCard> search(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                      @RequestParam(required = false) UUID interviewerId, @RequestParam(required = false) UUID roomId,
                                      @RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                      @RequestParam(required = false) String sort,
                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return service.search(new Filter(from, to, interviewerId, roomId, status, q, sort), page, size);
    }

    @GetMapping("/api/admin/interviews/needs-review")
    public Page<ReviewItem> needsReview(@RequestParam(defaultValue = "" + AdminInterviewService.NEEDS_REVIEW_DEFAULT_DAYS) int days,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return service.needsReview(days, page, size);
    }

    @GetMapping("/api/admin/interviews/{id}")
    public Detail detail(@PathVariable UUID id) { return service.detail(id); }
}
