package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.security.KeyPair;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;

/** Environment handling and PEM parsing, with generated keys only. */
class GitHubAppCredentialsTest {

    private static final String NOT_CONFIGURED = "GitHub App is not configured.";

    private final Map<String, String> env = new HashMap<>();
    private final GitHubAppCredentials credentials = new GitHubAppCredentials(env::get);

    private Logger logger;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logger = (Logger) LoggerFactory.getLogger("com.repoinsight.backend");
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.TRACE);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
        logger.setLevel(null);
    }

    private void configure(String id, String pem) {
        if (id != null) {
            env.put(GitHubAppCredentials.APP_ID_VARIABLE, id);
        }
        if (pem != null) {
            env.put(GitHubAppCredentials.PRIVATE_KEY_VARIABLE, pem);
        }
    }

    private AnalysisException failure() {
        return assertThrows(AnalysisException.class, credentials::privateKey);
    }

    private void assertFailsClosed(String pem) {
        AnalysisException e = failure();
        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals(NOT_CONFIGURED, e.getMessage());
        assertEquals(null, e.getCause());
        String key = GitHubAppTestKeys.body(GitHubAppTestKeys.pkcs8Pem());
        assertFalse(e.getMessage().contains(key.substring(40, 80)));
        for (ILoggingEvent event : logs.list) {
            assertFalse(event.getFormattedMessage().contains(GitHubAppTestKeys.fingerprint(GitHubAppTestKeys.pkcs8Pem())));
            assertEquals(null, event.getThrowableProxy());
        }
    }

    // ---- environment ----

    @Test
    void constructingWithoutAnyVariablesDoesNotFail() {
        // fail at first use, not at startup
        new GitHubAppCredentials(env::get);
        new GitHubAppCredentials();
    }

    @Test
    void aMissingAppIdFailsClosed() {
        configure(null, GitHubAppTestKeys.pkcs1Pem());
        assertFailsClosed(GitHubAppTestKeys.pkcs1Pem());
    }

    @Test
    void aMissingKeyFailsClosed() {
        configure("12345", null);
        assertFailsClosed(null);
    }

    @Test
    void blankValuesFailClosed() {
        configure("  ", GitHubAppTestKeys.pkcs1Pem());
        assertFailsClosed(null);
        configure("12345", "   ");
        assertFailsClosed(null);
    }

    @Test
    void aNonNumericOrNonPositiveAppIdFailsClosed() {
        for (String id : new String[] {"abc", "12x", "-5", "0", "1.5"}) {
            configure(id, GitHubAppTestKeys.pkcs1Pem());
            assertFailsClosed(null);
        }
    }

    @Test
    void theAppIdMayHaveSurroundingWhitespace() {
        configure(" 12345\n", GitHubAppTestKeys.pkcs1Pem());
        assertEquals(12345L, credentials.appId());
    }

    @Test
    void fixingTheEnvironmentWorksWithoutARestart() {
        configure("12345", null);
        failure();

        configure("12345", GitHubAppTestKeys.pkcs1Pem());

        assertEquals(12345L, credentials.appId());
    }

    @Test
    void theNamesOfTheMissingVariablesAreLoggedButNoValues() {
        configure("12345", null);
        failure();

        assertEquals(1, logs.list.size());
        assertEquals("GitHub App credentials are not usable: GITHUB_APP_PRIVATE_KEY is not set.",
                logs.list.get(0).getFormattedMessage());
    }

    // ---- PEM forms ----

    @Test
    void readsAPkcs8Key() {
        configure("1", GitHubAppTestKeys.pkcs8Pem());
        assertArrayEquals(GitHubAppTestKeys.privateKey().getEncoded(), credentials.privateKey().getEncoded());
    }

    @Test
    void readsAPkcs1KeyTheFormGitHubIssues() {
        String pem = GitHubAppTestKeys.pkcs1Pem();
        assertEquals("-----BEGIN RSA PRIVATE KEY-----", pem.lines().findFirst().orElseThrow());
        configure("1", pem);
        assertArrayEquals(GitHubAppTestKeys.privateKey().getEncoded(), credentials.privateKey().getEncoded());
    }

    @Test
    void readsLiteralBackslashNInsteadOfLineBreaks() {
        for (String pem : new String[] {GitHubAppTestKeys.pkcs1Pem(), GitHubAppTestKeys.pkcs8Pem()}) {
            env.clear();
            configure("1", pem.strip().replace("\n", "\\n"));
            assertFalse(env.get(GitHubAppCredentials.PRIVATE_KEY_VARIABLE).contains("\n"));
            assertArrayEquals(GitHubAppTestKeys.privateKey().getEncoded(),
                    new GitHubAppCredentials(env::get).privateKey().getEncoded());
        }
    }

    @Test
    void toleratesCrLfLineEndingsAndSurroundingWhitespace() {
        configure("1", "\n  " + GitHubAppTestKeys.pkcs1Pem().replace("\n", "\r\n") + "\n\n");
        assertArrayEquals(GitHubAppTestKeys.privateKey().getEncoded(), credentials.privateKey().getEncoded());
    }

    @Test
    void aKeyOnASingleLineBodyIsAccepted() {
        String pem = GitHubAppTestKeys.pkcs8Pem();
        configure("1", "-----BEGIN PRIVATE KEY-----\n" + GitHubAppTestKeys.body(pem) + "\n-----END PRIVATE KEY-----");
        assertArrayEquals(GitHubAppTestKeys.privateKey().getEncoded(), credentials.privateKey().getEncoded());
    }

    @Test
    void bothFormsCoverLongerLengthEncodings() {
        // a 3072-bit key has a PKCS#1 body over 1 KB, so the DER length needs two bytes
        KeyPair big = GitHubAppTestKeys.generate(3072);
        configure("1", GitHubAppTestKeys.pkcs1Pem(big));
        assertArrayEquals(big.getPrivate().getEncoded(), credentials.privateKey().getEncoded());
    }

    // ---- rejected keys ----

    @Test
    void rejectsKeysItCannotUseWithoutSayingWhy() {
        String good = GitHubAppTestKeys.pkcs1Pem();
        String[] bad = {
                "not a pem at all",
                GitHubAppTestKeys.publicKeyPem(),
                "-----BEGIN ENCRYPTED PRIVATE KEY-----\nQUJD\n-----END ENCRYPTED PRIVATE KEY-----",
                "-----BEGIN RSA PRIVATE KEY-----\n!!!notbase64!!!\n-----END RSA PRIVATE KEY-----",
                "-----BEGIN RSA PRIVATE KEY-----\nQUJDREVGRw==\n-----END RSA PRIVATE KEY-----",
                good.substring(0, good.length() / 2), // truncated: no footer
                good.replace("RSA PRIVATE KEY", "PRIVATE KEY"), // PKCS#1 body under a PKCS#8 header
        };
        for (String pem : bad) {
            env.clear();
            configure("1", pem);
            assertFailsClosed(pem);
        }
    }

    @Test
    void rejectsAnRsaKeyUnder2048Bits() {
        KeyPair weak = GitHubAppTestKeys.generate(1024);
        configure("1", GitHubAppTestKeys.pkcs1Pem(weak));
        assertFailsClosed(null);
        configure("1", GitHubAppTestKeys.pkcs8Pem(weak));
        assertFailsClosed(null);
    }

    @Test
    void rejectsANonRsaKey() throws Exception {
        java.security.KeyPairGenerator ec = java.security.KeyPairGenerator.getInstance("EC");
        ec.initialize(256);
        KeyPair pair = ec.generateKeyPair();
        configure("1", GitHubAppTestKeys.pkcs8Pem(pair));
        assertFailsClosed(null);
    }

    @Test
    void toStringShowsNothing() {
        configure("12345", GitHubAppTestKeys.pkcs1Pem());
        credentials.privateKey();

        assertEquals("GitHubAppCredentials[redacted]", credentials.toString());
    }
}
