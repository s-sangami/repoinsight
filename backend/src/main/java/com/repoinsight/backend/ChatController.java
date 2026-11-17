package com.repoinsight.backend;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {

    private final ChatService chatService;
    private final ApiExceptionHandler exceptionHandler;

    public ChatController(ChatService chatService, ApiExceptionHandler exceptionHandler) {
        this.chatService = chatService;
        this.exceptionHandler = exceptionHandler;
    }

    @PostMapping("/api/repos/{owner}/{repo}/chat")
    public ResponseEntity<?> chat(
            @PathVariable String owner,
            @PathVariable String repo,
            @RequestBody ChatRequest request) {

        if (request.question() == null || request.question().isBlank()) {
            return exceptionHandler.badParameter("question must not be blank");
        }

        try {
            ChatResponse response = chatService.chat(owner, repo, request.question());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
        } catch (ChatException e) {
            return exceptionHandler.chatError(e);
        }
    }
}
