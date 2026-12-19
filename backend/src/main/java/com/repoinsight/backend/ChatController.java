package com.repoinsight.backend;

import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/**
 * POST /api/repos/{owner}/{repo}/chat (docs/chat-api.md). At most {@code app.chat.requests-per-minute}
 * requests a minute per client IP; over that is 429 with Retry-After. Behind a load balancer the IP is
 * the one Tomcat resolves (set server.forward-headers-strategy=native only when a trusted proxy sets
 * X-Forwarded-For, or every client can pick its own address).
 */
@RestController
@ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
public class ChatController {

    private final ChatService service;
    private final FixedWindowLimiter limiter;

    @org.springframework.beans.factory.annotation.Autowired
    public ChatController(ChatService service, ChatProperties props) {
        this(service, new FixedWindowLimiter(props.requestsPerMinute(), "app.chat.requests-per-minute"));
    }

    ChatController(ChatService service, FixedWindowLimiter limiter) {
        this.service = service;
        this.limiter = limiter;
    }

    @PostMapping("/api/repos/{owner}/{repo}/chat")
    public ResponseEntity<ChatService.ChatResponse> chat(@PathVariable String owner, @PathVariable String repo,
                                                         @RequestBody(required = false) Map<String, Object> body,
                                                         HttpServletRequest request) {
        limiter.check(request.getRemoteAddr()); // counts the call before any work; over the limit throws, handled as 429
        String question = ChatService.validateQuestion(body == null ? null : body.get("question"));
        ChatService.ChatResponse response = service.answer(owner, repo, question);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }
}
