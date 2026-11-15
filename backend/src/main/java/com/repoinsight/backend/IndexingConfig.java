package com.repoinsight.backend;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({IndexingProperties.class, GeminiProperties.class})
public class IndexingConfig {
}
