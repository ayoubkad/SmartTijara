package com.smarttijara.instagram;

import com.smarttijara.security.AuthenticatedSeller;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class InstagramMessageMediaController {
    private final InstagramMessageMediaService media;

    @GetMapping("/api/conversations/{conversationId}/attachments/{attachmentId}/access")
    public ResponseEntity<InstagramMessageMediaService.Access> access(@AuthenticationPrincipal AuthenticatedSeller seller,
            @PathVariable UUID conversationId, @PathVariable UUID attachmentId) {
        if (seller == null || seller.sellerId() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(media.access(seller.sellerId(), conversationId, attachmentId));
    }
}
