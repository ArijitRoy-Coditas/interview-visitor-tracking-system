package com.coditas.visitortracker.photo;

import com.coditas.visitortracker.auth.AuthUser;
import com.coditas.visitortracker.common.ApiException;
import com.coditas.visitortracker.interview.Interview;
import com.coditas.visitortracker.interview.InterviewAccess;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PhotoController {
    private final InterviewAccess access;
    private final PhotoService photos;
    private final JdbcClient jdbc;

    public PhotoController(InterviewAccess access, PhotoService photos, JdbcClient jdbc) {
        this.access = access; this.photos = photos; this.jdbc = jdbc;
    }

    @GetMapping("/api/interviews/{id}/photo")
    public ResponseEntity<byte[]> photo(@PathVariable UUID id, @AuthenticationPrincipal AuthUser user) {
        Interview iv = access.require(id, user);
        String key = jdbc.sql("SELECT photo_key FROM candidates WHERE id=:c AND purged_at IS NULL").param("c", iv.candidateId())
                .query(String.class).optional().orElseThrow(() -> ApiException.notFound("Photo"));
        byte[] bytes = photos.load(key).orElseThrow(() -> ApiException.notFound("Photo"));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }
}
