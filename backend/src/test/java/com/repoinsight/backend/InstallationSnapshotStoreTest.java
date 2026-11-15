package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The in-memory snapshot of a user's installations: lifetime and bounds. */
class InstallationSnapshotStoreTest {

    private static final Instant START = Instant.parse("2026-06-01T12:00:00Z");

    private static final class MutableClock extends Clock {
        private Instant now = START;

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static GitHubUserClient.InstallationList list(String account) {
        return new GitHubUserClient.InstallationList(
                List.of(new GitHubUserClient.Installation(1, account, List.of(account + "/repo"))), false);
    }

    @Test
    void aStoredSnapshotIsReturnedUntilItExpires() {
        MutableClock clock = new MutableClock();
        InstallationSnapshotStore store = new InstallationSnapshotStore(10, clock);
        store.put("s1", list("a"), START.plusSeconds(60));

        assertEquals(list("a"), store.get("s1").orElseThrow());

        clock.advanceSeconds(59);
        assertTrue(store.get("s1").isPresent());

        clock.advanceSeconds(1); // exactly at expiry: gone
        assertFalse(store.get("s1").isPresent());
        assertEquals(0, store.size(), "an expired entry is dropped when it is looked up");
    }

    @Test
    void anUnknownIdHasNoSnapshot() {
        assertFalse(new InstallationSnapshotStore(10, new MutableClock()).get("nope").isPresent());
    }

    @Test
    void putReplacesTheSnapshotOfTheSameId() {
        InstallationSnapshotStore store = new InstallationSnapshotStore(10, new MutableClock());
        store.put("s1", list("a"), START.plusSeconds(60));
        store.put("s1", list("b"), START.plusSeconds(60));

        assertEquals(list("b"), store.get("s1").orElseThrow());
        assertEquals(1, store.size());
    }

    @Test
    void expiredEntriesAreDroppedBeforeLiveOnesWhenTheStoreIsFull() {
        MutableClock clock = new MutableClock();
        InstallationSnapshotStore store = new InstallationSnapshotStore(2, clock);
        store.put("old", list("old"), START.plusSeconds(10));
        store.put("live", list("live"), START.plusSeconds(1000));
        clock.advanceSeconds(20); // "old" has expired but nobody looked it up

        store.put("new", list("new"), START.plusSeconds(1020));

        assertEquals(2, store.size());
        assertTrue(store.get("live").isPresent());
        assertTrue(store.get("new").isPresent());
    }

    @Test
    void whenEverythingIsLiveTheEntryClosestToExpiryGoesAndTheNewOneStays() {
        InstallationSnapshotStore store = new InstallationSnapshotStore(2, new MutableClock());
        store.put("soon", list("soon"), START.plusSeconds(100));
        store.put("later", list("later"), START.plusSeconds(900));

        store.put("newest", list("newest"), START.plusSeconds(500));

        assertEquals(2, store.size());
        assertFalse(store.get("soon").isPresent());
        assertTrue(store.get("later").isPresent());
        assertTrue(store.get("newest").isPresent());
    }

    @Test
    void theNewEntryIsKeptEvenWhenItExpiresSoonestAndTheStoreStaysBounded() {
        InstallationSnapshotStore store = new InstallationSnapshotStore(2, new MutableClock());
        store.put("a", list("a"), START.plusSeconds(900));
        store.put("b", list("b"), START.plusSeconds(800));

        store.put("c", list("c"), START.plusSeconds(10));

        assertEquals(2, store.size());
        assertTrue(store.get("c").isPresent());
    }

    @Test
    void theSizeStaysAtTheBoundUnderManySignIns() {
        InstallationSnapshotStore store = new InstallationSnapshotStore(5, new MutableClock());
        for (int i = 0; i < 100; i++) {
            store.put("s" + i, list("a" + i), START.plusSeconds(1000 + i));
        }

        assertEquals(5, store.size());
        assertTrue(store.get("s99").isPresent());
        assertFalse(store.get("s0").isPresent());
    }

    @Test
    void aNonPositiveBoundStillKeepsTheLatestSnapshot() {
        InstallationSnapshotStore store = new InstallationSnapshotStore(0, new MutableClock());
        store.put("a", list("a"), START.plusSeconds(60));
        store.put("b", list("b"), START.plusSeconds(60));

        assertEquals(1, store.size());
        assertTrue(store.get("b").isPresent());
    }
}
