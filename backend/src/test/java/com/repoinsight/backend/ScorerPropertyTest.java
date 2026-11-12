package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import tools.jackson.databind.json.JsonMapper;

/** analysis.scorer defaults to the risk.py job; the Java scorer reads its config at startup. */
class ScorerPropertyTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static AnalysisProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
                .bindOrCreate("analysis", AnalysisProperties.class);
    }

    @Test
    void defaultsToPython() {
        AnalysisProperties props = bind(Map.of());
        assertEquals(AnalysisProperties.Scorer.PYTHON, props.scorer());
        assertEquals("../config/weights.json", props.weightsConfig());
    }

    @Test
    void javaIsSelectedByProperty() {
        assertEquals(AnalysisProperties.Scorer.JAVA, bind(Map.of("analysis.scorer", "java")).scorer());
    }

    @Test
    void pythonScorerDoesNotNeedTheConfigFile() throws IOException {
        // risk.py reads weights.json itself; the Java scorer must not even look at a bad path
        new JavaScorer(bind(Map.of("analysis.weights-config", "does/not/exist.json")), JSON);
    }

    @Test
    void javaScorerFailsAtStartupOnAMissingConfig() {
        AnalysisProperties props = bind(Map.of("analysis.scorer", "java", "analysis.weights-config", "does/not/exist.json"));
        assertThrows(IOException.class, () -> new JavaScorer(props, JSON));
    }
}
