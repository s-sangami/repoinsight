package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;

import tools.jackson.databind.json.JsonMapper;

/** Spring wiring of the chat beans without a database: switch, fail-fast on a missing key, constructor choice. */
class ChatWiringTest {

    @Configuration
    @EnableConfigurationProperties(ChatProperties.class)
    @Import({ChatStartupCheck.class, OpenAiCompatibleClient.class, ChatController.class})
    static class Beans {
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean ChatService chatService() { return mock(ChatService.class); }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Beans.class);

    @Test
    void disabledMeansNoChatBeansAndNoKeyNeeded() {
        runner.run(ctx -> {
            assertTrue(ctx.getStartupFailure() == null);
            assertTrue(ctx.getBeansOfType(ChatController.class).isEmpty());
            assertTrue(ctx.getBeansOfType(LlmClient.class).isEmpty());
        });
    }

    @Test
    void enabledWithoutAKeyFailsStartupNamingTheVariable() {
        runner.withPropertyValues("app.chat.enabled=true").run(ctx -> {
            Throwable failure = ctx.getStartupFailure();
            assertNotNull(failure, "startup must fail");
            Throwable root = failure;
            StringBuilder messages = new StringBuilder();
            for (Throwable t = failure; t != null; t = t.getCause()) {
                messages.append(t.getMessage()).append('\n');
                root = t;
            }
            assertTrue(messages.toString().contains("GEMINI_API_KEY"), messages.toString());
        });
    }

    @Test
    void enabledWithAKeyWiresTheControllerAndTheClient() {
        runner.withPropertyValues("app.chat.enabled=true", "app.chat.api-key=placeholder-not-a-real-key").run(ctx -> {
            assertTrue(ctx.getStartupFailure() == null, String.valueOf(ctx.getStartupFailure()));
            assertNotNull(ctx.getBean(ChatController.class));
            assertNotNull(ctx.getBean(LlmClient.class));
        });
    }

    @Test
    void commaSeparatedModelsEnvVarBindsToList() {
        runner.withPropertyValues("app.chat.enabled=true", "app.chat.api-key=placeholder-not-a-real-key",
                "app.chat.models=alpha,bravo,charlie").run(ctx -> {
            assertTrue(ctx.getStartupFailure() == null, String.valueOf(ctx.getStartupFailure()));
            ChatProperties props = ctx.getBean(ChatProperties.class);
            assertEquals(List.of("alpha", "bravo", "charlie"), props.models());
        });
    }
}
