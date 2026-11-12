package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RepoSettingsStoreTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    private final RepoSettingsRepository repository = mock(RepoSettingsRepository.class);
    private final RepoSettingsService service =
            new RepoSettingsService(repository, JSON, Clock.fixed(NOW, ZoneOffset.UTC));

    private static JsonNode body(String json) {
        return JSON.readTree(json);
    }

    private static String badMessage(String json) {
        AnalysisException e = assertThrows(AnalysisException.class, () -> RepoSettingsValidator.validate(body(json)));
        assertEquals(ErrorCode.BAD_PARAMETER, e.code());
        return e.getMessage();
    }

    // ---- validation

    @Test
    void anEmptyBodyIsTheDefaults() {
        RepoSettings s = RepoSettingsValidator.validate(body("{}"));
        assertEquals(RepoSettings.DEFAULTS, s);
    }

    @Test
    void validValuesAreKeptTrimmedAndDeduplicated() {
        RepoSettings s = RepoSettingsValidator.validate(
                body("{\"highThreshold\":80,\"mutedFiles\":[\" src/a.py\",\"src/a.py\",\"src/[id].py\"]}"));
        assertEquals(80, s.highThreshold());
        assertEquals(Set.of("src/a.py", "src/[id].py"), s.mutedFiles());
    }

    @Test
    void theThresholdRangeAndTypeAreEnforced() {
        assertEquals("highThreshold must be greater than 40", badMessage("{\"highThreshold\":40}"));
        assertEquals("highThreshold must be greater than 40", badMessage("{\"highThreshold\":0}"));
        assertEquals("highThreshold must be at most 100", badMessage("{\"highThreshold\":101}"));
        assertEquals("highThreshold must be an integer.", badMessage("{\"highThreshold\":65.5}"));
        assertEquals("highThreshold must be an integer.", badMessage("{\"highThreshold\":\"65\"}"));
        assertEquals("highThreshold must be an integer.", badMessage("{\"highThreshold\":null}"));
        assertEquals("highThreshold must be an integer.", badMessage("{\"highThreshold\":99999999999}"));
        RepoSettingsValidator.validate(body("{\"highThreshold\":41}"));
        RepoSettingsValidator.validate(body("{\"highThreshold\":100}"));
    }

    @Test
    void pathsMustBeExactRepoRelativePaths() {
        for (String bad : new String[] {"", "  ", "/abs.py", "dir/", "a\\\\b.py", "a//b.py", "a/../b.py", "./a.py",
                "src/*.py", "src/a?.py", "a\\u0000b", "a\\nb"}) {
            badMessage("{\"mutedFiles\":[\"" + bad + "\"]}");
        }
        badMessage("{\"mutedFiles\":[\"" + "x".repeat(1025) + "\"]}");
        RepoSettingsValidator.validate(body("{\"mutedFiles\":[\"" + "x".repeat(1024) + "\"]}"));
    }

    @Test
    void theNumberOfMutedFilesIsCapped() {
        StringBuilder many = new StringBuilder("{\"mutedFiles\":[");
        for (int i = 0; i <= RepoSettingsValidator.MAX_MUTED_FILES; i++) {
            many.append(i == 0 ? "" : ",").append("\"f").append(i).append(".py\"");
        }
        badMessage(many.append("]}").toString());
        // exactly the maximum is fine
        StringBuilder max = new StringBuilder("{\"mutedFiles\":[");
        for (int i = 0; i < RepoSettingsValidator.MAX_MUTED_FILES; i++) {
            max.append(i == 0 ? "" : ",").append("\"f").append(i).append(".py\"");
        }
        assertEquals(500, RepoSettingsValidator.validate(body(max.append("]}").toString())).mutedFiles().size());
    }

    @Test
    void shapeErrorsAndUnknownFieldsAreRejected() {
        badMessage("[]");
        badMessage("\"x\"");
        badMessage("{\"mutedFiles\":\"a.py\"}");
        badMessage("{\"mutedFiles\":[1]}");
        badMessage("{\"mutedFiles\":[null]}");
        assertTrue(badMessage("{\"threshold\":70}").startsWith("Unknown field"));
        assertThrows(AnalysisException.class, () -> RepoSettingsValidator.validate(null));
    }

    // ---- store

    @Test
    void aRepoWithNothingSavedHasTheDefaults() {
        when(repository.findById("a/b")).thenReturn(Optional.empty());

        RepoSettingsService.StoredSettings stored = service.get("A/B");

        assertEquals(RepoSettings.DEFAULTS, stored.settings());
        assertFalse(stored.saved());
        assertNull(stored.updatedAt());
        assertEquals(RepoSettings.DEFAULTS, service.forRepo("a/b"));
    }

    @Test
    void savedSettingsAreStoredUnderTheLowerCaseKeyAndReadBack() {
        when(repository.saveAndFlush(any(RepoSettingsEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        RepoSettingsService.StoredSettings saved =
                service.save("Owner/Name", new RepoSettings(80, Set.of("b.py", "a.py")));

        assertTrue(saved.saved());
        assertEquals(NOW, saved.updatedAt());
        assertEquals(80, saved.settings().highThreshold());
        assertEquals(Set.of("a.py", "b.py"), saved.settings().mutedFiles());

        when(repository.findById("owner/name")).thenReturn(Optional.of(
                new RepoSettingsEntity("owner/name", 80, "[\"a.py\",\"b.py\"]", NOW)));
        assertEquals(80, service.forRepo("OWNER/name").highThreshold());
        assertEquals(Set.of("a.py", "b.py"), service.forRepo("owner/name").mutedFiles());
    }

    @Test
    void aFailedSaveIsSettingsSaveFailed() {
        when(repository.saveAndFlush(any(RepoSettingsEntity.class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        AnalysisException e = assertThrows(AnalysisException.class,
                () -> service.save("a/b", RepoSettings.DEFAULTS));

        assertEquals(ErrorCode.SETTINGS_SAVE_FAILED, e.code());
        assertEquals("The settings could not be saved.", e.getMessage());
    }

    @Test
    void aFailedReadIsNotTurnedIntoDefaults() {
        when(repository.findById("a/b")).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThrows(DataAccessResourceFailureException.class, () -> service.forRepo("a/b"));
    }
}
