package com.smarttijara.instagram;

import com.smarttijara.security.AuthenticatedSeller;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/integrations/instagram/media")
@RequiredArgsConstructor
public class InstagramMediaController {
    private final InstagramMediaService media;
    @GetMapping
    public InstagramMediaService.MediaPage list(@AuthenticationPrincipal AuthenticatedSeller seller,
                                                @RequestParam(defaultValue = "false") boolean stories, @RequestParam(required = false) Long before) {
        return media.list(InstagramIntegrationController.sellerId(seller), stories, before);
    }
    @PostMapping("/import")
    public InstagramMediaService.ImportResult sync(@AuthenticationPrincipal AuthenticatedSeller seller, @RequestBody(required = false) ImportRequest request) {
        return media.importMedia(InstagramIntegrationController.sellerId(seller), request != null && request.stories(), request == null ? null : request.after());
    }
    public record ImportRequest(boolean stories, String after) {}
}
