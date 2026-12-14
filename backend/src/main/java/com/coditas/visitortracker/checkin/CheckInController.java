package com.coditas.visitortracker.checkin;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.interview.InterviewCard;
import com.coditas.visitortracker.interview.InterviewCardService;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class CheckInController {
    private final CheckInService service;
    private final InterviewCardService cards;

    public CheckInController(CheckInService service, InterviewCardService cards) { this.service = service; this.cards = cards; }

    @PostMapping(value = "/api/guard/check-ins", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public InterviewCard checkIn(@RequestPart("data") @Valid CheckInRequest data, @RequestPart("photo") MultipartFile photo,
                                 @AuthenticationPrincipal AuthUser guard) throws IOException {
        if (photo == null || photo.isEmpty()) throw ApiException.badRequest("PHOTO_REQUIRED", "A photo is required.");
        UUID id = service.checkIn(data, photo.getBytes(), guard);
        return cards.get(id);
    }
}
