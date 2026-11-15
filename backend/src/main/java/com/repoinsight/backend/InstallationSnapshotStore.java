package com.repoinsight.backend;

import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The installations and repositories a user could see at sign-in, kept in memory under a random
 * session id until the session ends. It holds names and ids only, never the GitHub token, and a lost
 * entry costs the user one new sign-in.
 *
 * <p>It is per instance, so behind several instances a request that lands on another instance finds
 * nothing and the user signs in again. It is bounded: when it grows past {@code maxSnapshots},
 * expired entries are dropped first, then the ones closest to expiry.
 */
@Component
public class InstallationSnapshotStore {

    private record Entry(GitHubUserClient.InstallationList value, Instant expiresAt) {}

    private final int maxSnapshots;
    private final Clock clock;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    @Autowired
    public InstallationSnapshotStore(@Value("${app.installations.max-snapshots:200}") int maxSnapshots) {
        this(maxSnapshots, Clock.systemUTC());
    }

    InstallationSnapshotStore(int maxSnapshots, Clock clock) {
        this.maxSnapshots = Math.max(1, maxSnapshots);
        this.clock = clock;
    }

    public synchronized void put(String sessionId, GitHubUserClient.InstallationList value, Instant expiresAt) {
        entries.put(sessionId, new Entry(value, expiresAt));
        if (entries.size() > maxSnapshots) {
            sweep(clock.instant());
        }
        while (entries.size() > maxSnapshots) {
            evictSoonestToExpire(sessionId);
        }
    }

    /** The snapshot, or empty when there is none for this id or it has expired. */
    public Optional<GitHubUserClient.InstallationList> get(String sessionId) {
        Entry entry = entries.get(sessionId);
        if (entry == null) {
            return Optional.empty();
        }
        if (!entry.expiresAt().isAfter(clock.instant())) {
            entries.remove(sessionId, entry);
            return Optional.empty();
        }
        return Optional.of(entry.value());
    }

    int size() {
        return entries.size();
    }

    private void sweep(Instant now) {
        Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            if (!it.next().expiresAt().isAfter(now)) {
                it.remove();
            }
        }
    }

    /** Never evicts the entry just added, so a sign-in that just finished always has its snapshot. */
    private void evictSoonestToExpire(String keep) {
        String victim = null;
        Instant soonest = null;
        for (Map.Entry<String, Entry> e : entries.entrySet()) {
            if (e.getKey().equals(keep)) {
                continue;
            }
            if (soonest == null || e.getValue().expiresAt().isBefore(soonest)) {
                soonest = e.getValue().expiresAt();
                victim = e.getKey();
            }
        }
        if (victim == null) {
            return; // only the new entry is left, which cannot happen with maxSnapshots >= 1
        }
        entries.remove(victim);
    }

    @Override
    public String toString() {
        return "InstallationSnapshotStore[" + entries.size() + "]";
    }
}
