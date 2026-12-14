package com.coditas.visitortracker.checkin;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CheckInRequest(
        @NotNull UUID clientRequestId,
        @NotBlank @Size(min = 2, max = 100) String fullName,
        @NotBlank @Size(max = 30) String phone,
        @NotBlank @Email @Size(max = 200) String email,
        @Size(max = 30) String idProofType,
        @Size(max = 50) String idProofNumber,
        @NotBlank @Size(max = 100) String position,
        @NotNull UUID interviewerId,
        @NotNull UUID roomId,
        Integer allottedMinutes,
        Boolean confirmRoomConflict,
        Boolean noticeAcknowledged) {}
