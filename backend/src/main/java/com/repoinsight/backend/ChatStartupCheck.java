package com.repoinsight.backend;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/** Fails startup with a clear message when chat is enabled but GEMINI_API_KEY is not set. The key is never printed. */
@Component
@ConditionalOnProperty(prefix = "app.chat", name = "enabled", havingValue = "true")
public class ChatStartupCheck {

    private final ChatProperties props;

    public ChatStartupCheck(ChatProperties props) {
        this.props = props;
    }

    @PostConstruct
    void check() {
        if (!props.keyConfigured()) {
            throw new IllegalStateException("app.chat.enabled=true but the GEMINI_API_KEY environment variable is not set. "
                    + "Set it (in production it is injected from AWS Secrets Manager) or set app.chat.enabled=false.");
        }
        if (props.models().isEmpty()) {
            throw new IllegalStateException("app.chat.enabled=true but app.chat.models is empty.");
        }
    }
}
