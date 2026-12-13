package com.repoinsight.backend;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * In-memory chunk indexes keyed by (repo, commit_sha), least recently used out first, at most
 * {@code maxRepos} entries. Loading a new commit of a repo drops that repo's older commits, so a
 * re-index does not leave two copies in memory. Loads run one at a time (they are rare and big).
 */
public final class ChatIndexCache {

    private static final Logger log = LoggerFactory.getLogger(ChatIndexCache.class);

    private record Key(String repo, String sha) {}

    private final int maxRepos;
    private final Map<Key, ChunkSearcher.Index> entries = new LinkedHashMap<>(16, 0.75f, true);

    public ChatIndexCache(int maxRepos) {
        this.maxRepos = Math.max(1, maxRepos);
    }

    public synchronized ChunkSearcher.Index get(String repo, String sha, Supplier<ChunkSearcher.Index> loader) {
        Key key = new Key(repo, sha);
        ChunkSearcher.Index hit = entries.get(key);
        if (hit != null) {
            return hit;
        }
        entries.keySet().removeIf(k -> k.repo().equals(repo)); // an older commit of this repo
        ChunkSearcher.Index loaded = loader.get();
        entries.put(key, loaded);
        Iterator<Key> it = entries.keySet().iterator();
        while (entries.size() > maxRepos && it.hasNext()) {
            Key eldest = it.next();
            log.info("Chat index cache full: dropping {} at {}", eldest.repo(), eldest.sha());
            it.remove();
        }
        return loaded;
    }

    public synchronized int size() {
        return entries.size();
    }
}
