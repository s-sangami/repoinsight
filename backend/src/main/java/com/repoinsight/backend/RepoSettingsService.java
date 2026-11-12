package com.repoinsight.backend;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The store of per-repo review settings, and the {@link SettingsProvider} the PR review reads. A repo
 * with nothing saved has the defaults. A failing read is not turned into defaults: the review fails
 * (and posts its neutral check) rather than judge a PR by a threshold the repo did not choose.
 */
@Service
public class RepoSettingsService implements SettingsProvider {

    /** {@code updatedAt} is null and {@code saved} false when the repo has no saved settings. */
    public record StoredSettings(RepoSettings settings, Instant updatedAt, boolean saved) {}

    private static final Logger log = LoggerFactory.getLogger(RepoSettingsService.class);

    private final RepoSettingsRepository repository;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public RepoSettingsService(RepoSettingsRepository repository, JsonMapper json) {
        this(repository, json, Clock.systemUTC());
    }

    RepoSettingsService(RepoSettingsRepository repository, JsonMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public RepoSettings forRepo(String repoFullName) {
        return get(repoFullName).settings();
    }

    public StoredSettings get(String repoFullName) {
        Optional<RepoSettingsEntity> row = repository.findById(ScoredResultService.repoKey(repoFullName));
        return row.map(this::toStored).orElse(new StoredSettings(RepoSettings.DEFAULTS, null, false));
    }

    /** Replaces the repo's settings. A storage failure is SETTINGS_SAVE_FAILED. */
    public StoredSettings save(String repoFullName, RepoSettings settings) {
        String key = ScoredResultService.repoKey(repoFullName);
        try {
            String muted = json.writeValueAsString(RepoSettingsValidator.sorted(settings.mutedFiles()));
            RepoSettingsEntity saved = repository.saveAndFlush(
                    new RepoSettingsEntity(key, settings.highThreshold(), muted, clock.instant()));
            return toStored(saved);
        } catch (DataAccessException | JacksonException e) {
            log.error("Could not save the settings of {}: {}", key, e.getClass().getSimpleName());
            throw new AnalysisException(ErrorCode.SETTINGS_SAVE_FAILED, "The settings could not be saved.");
        }
    }

    private StoredSettings toStored(RepoSettingsEntity e) {
        List<String> muted = json.readValue(e.getMutedFilesJson(),
                json.getTypeFactory().constructCollectionType(List.class, String.class));
        return new StoredSettings(new RepoSettings(e.getHighThreshold(), new LinkedHashSet<>(muted)),
                e.getUpdatedAt(), true);
    }
}
