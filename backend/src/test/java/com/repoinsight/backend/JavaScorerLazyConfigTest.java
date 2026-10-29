package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import tools.jackson.databind.json.JsonMapper;

/** Outside analysis.scorer=java the weights file is read on first use, never at startup. */
class JavaScorerLazyConfigTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static AnalysisProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
                .bindOrCreate("analysis", AnalysisProperties.class);
    }

    @Test
    void configVersionComesFromWeightsJson() throws IOException {
        JavaScorer scorer = new JavaScorer(bind(Map.of("analysis.weights-config", "../config/weights.json")), JSON);

        String expected = JSON.readTree(Path.of("../config/weights.json")).get("version").asString();
        assertEquals(expected, scorer.configVersion());
    }

    @Test
    void aMissingFileFailsOnFirstUseWithAnInternalError() throws IOException {
        JavaScorer scorer = new JavaScorer(bind(Map.of("analysis.weights-config", "does/not/exist.json")), JSON);

        AnalysisException e = assertThrows(AnalysisException.class, scorer::configVersion);

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
    }

    @Test
    void aMalformedFileFailsOnFirstUseAndFixingItWorksWithoutARestart(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("weights.json");
        Files.writeString(file, "{ not json");
        JavaScorer scorer = new JavaScorer(bind(Map.of("analysis.weights-config", file.toString())), JSON);

        assertEquals(ErrorCode.INTERNAL_ERROR, assertThrows(AnalysisException.class, scorer::configVersion).code());

        Files.copy(Path.of("../config/weights.json"), file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertEquals("weights-v0.1", scorer.configVersion());
    }
}
