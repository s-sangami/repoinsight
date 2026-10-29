package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The SQL side of the store, against the local PostgreSQL the app is configured for (port 5433).
 * Skipped when it is not reachable. Every row it writes belongs to a repo named dbtest/*, which is
 * cleared before and after each test.
 */
@SpringBootTest
class ScoredResultStoreDbTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String V1 = "weights-v0.1";
    private static final String REPO = "dbtest/store";

    @BeforeAll
    static void requireDatabase() {
        boolean up;
        try (Connection ignored = DriverManager.getConnection(
                "jdbc:postgresql://localhost:5433/repoinsight", "postgres", "postgres")) {
            up = true;
        } catch (Exception e) {
            up = false;
        }
        assumeTrue(up, "PostgreSQL is not reachable on localhost:5433");
    }

    @Autowired ScoredResultService service;
    @MockitoSpyBean ScoredResultRepository repository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("delete from scored_results where repo like 'dbtest/%'");
    }

    private static String sha(int n) {
        return String.format("%040x", n);
    }

    private static JsonNode result(String marker) {
        return JSON.createObjectNode().put("repo", REPO).put("marker", marker).put("unicode", "naïve ☃");
    }

    private int count(String repo) {
        return jdbc.queryForObject("select count(*) from scored_results where repo = ?", Integer.class, repo);
    }

    @Test
    void resultJsonIsStoredAsRealJsonbNotAnEncodedString() {
        service.save(REPO, sha(1), V1, result("one"));

        String type = jdbc.queryForObject("""
                select data_type from information_schema.columns
                where table_name = 'scored_results' and column_name = 'result_json'""", String.class);
        String marker = jdbc.queryForObject("select result_json->>'marker' from scored_results where repo = ?",
                String.class, REPO);
        assertEquals("jsonb", type);
        assertEquals("one", marker); // null if the document had been stored as a JSON string

        ScoredResultService.ScoredResult found = service.findForHead(REPO, sha(1), V1).orElseThrow();
        assertEquals(result("one"), found.result());
    }

    @Test
    void theDatabaseEnforcesTheUniqueKey() {
        service.save(REPO, sha(1), V1, result("one"));

        assertThrows(DataIntegrityViolationException.class, () -> repository.saveAndFlush(
                new ScoredResultEntity(REPO, sha(1), V1, Instant.now(), "{}")));
        // A different config version is a different key
        repository.saveAndFlush(new ScoredResultEntity(REPO, sha(1), "weights-v0.2", Instant.now(), "{}"));
        assertEquals(2, count(REPO));
    }

    @Test
    void keepsTheNewestThreeAndLeavesOtherReposAlone() {
        service.save("dbtest/other", sha(1), V1, result("other"));
        for (int i = 1; i <= 5; i++) {
            service.save(REPO, sha(i), V1, result("r" + i));
        }

        assertEquals(3, count(REPO));
        assertTrue(service.findForHead(REPO, sha(1), V1).isEmpty());
        assertTrue(service.findForHead(REPO, sha(2), V1).isEmpty());
        assertTrue(service.findForHead(REPO, sha(5), V1).isPresent());
        assertEquals(1, count("dbtest/other"));
    }

    @Test
    void aFailedTrimRollsBackTheInsert() {
        service.save(REPO, sha(1), V1, result("one"));
        service.save(REPO, sha(2), V1, result("two"));
        service.save(REPO, sha(3), V1, result("three"));
        doThrow(new IllegalStateException("delete failed")).when(repository).deleteAllById(any());

        assertThrows(IllegalStateException.class, () -> service.save(REPO, sha(4), V1, result("four")));

        assertEquals(3, count(REPO));
        assertTrue(service.findForHead(REPO, sha(4), V1).isEmpty());
        assertTrue(service.findForHead(REPO, sha(1), V1).isPresent());
    }

    @Test
    void concurrentSavesOfOneKeyStoreOneRow() throws Exception {
        runConcurrently(8, i -> service.save(REPO, sha(1), V1, result("t" + i)));

        assertEquals(1, count(REPO));
    }

    @Test
    void concurrentSavesOfDifferentShasNeverLeaveMoreThanThree() throws Exception {
        runConcurrently(12, i -> service.save(REPO, sha(i + 1), V1, result("t" + i)));

        assertEquals(3, count(REPO));
    }

    private void runConcurrently(int threads, java.util.function.IntConsumer task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    task.accept(n);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(); // rethrows a unique-violation or deadlock from any thread
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
