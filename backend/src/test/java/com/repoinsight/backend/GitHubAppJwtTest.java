package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

class GitHubAppJwtTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static GitHubAppCredentials credentials(Map<String, String> env) {
        return new GitHubAppCredentials(env::get);
    }

    private static GitHubAppJwt jwtFor(String appId) {
        return new GitHubAppJwt(credentials(Map.of(
                GitHubAppCredentials.APP_ID_VARIABLE, appId,
                GitHubAppCredentials.PRIVATE_KEY_VARIABLE, GitHubAppTestKeys.pkcs1Pem())), CLOCK);
    }

    @Test
    void isSignedWithRs256AndVerifiesWithThePublicKey() throws Exception {
        SignedJWT jwt = SignedJWT.parse(jwtFor("12345").create());

        assertEquals(JWSAlgorithm.RS256, jwt.getHeader().getAlgorithm());
        assertEquals(JOSEObjectType.JWT, jwt.getHeader().getType());
        assertTrue(jwt.verify(new RSASSAVerifier(GitHubAppTestKeys.publicKey())));
    }

    @Test
    void doesNotVerifyWithAnotherKey() throws Exception {
        SignedJWT jwt = SignedJWT.parse(jwtFor("12345").create());

        assertFalse(jwt.verify(new RSASSAVerifier((java.security.interfaces.RSAPublicKey)
                GitHubAppTestKeys.generate(2048).getPublic())));
    }

    @Test
    void carriesTheAppIdAndTheRequiredTimes() throws Exception {
        JWTClaimsSet claims = SignedJWT.parse(jwtFor("12345").create()).getJWTClaimsSet();

        assertEquals("12345", claims.getIssuer());
        assertEquals(NOW.minusSeconds(60), claims.getIssueTime().toInstant());
        assertEquals(NOW.plusSeconds(9 * 60), claims.getExpirationTime().toInstant());
    }

    @Test
    void expiresWithinTenMinutesOfNowAndOfIssue() throws Exception {
        JWTClaimsSet claims = SignedJWT.parse(jwtFor("1").create()).getJWTClaimsSet();

        long fromNow = claims.getExpirationTime().toInstant().getEpochSecond() - NOW.getEpochSecond();
        long fromIssue = claims.getExpirationTime().toInstant().getEpochSecond()
                - claims.getIssueTime().toInstant().getEpochSecond();
        assertTrue(fromNow < 600, "GitHub rejects an exp more than 10 minutes ahead");
        assertTrue(fromIssue <= 600);
    }

    @Test
    void hasOnlyTheClaimsGitHubNeeds() throws Exception {
        JWTClaimsSet claims = SignedJWT.parse(jwtFor("1").create()).getJWTClaimsSet();

        assertEquals(java.util.Set.of("iss", "iat", "exp"), claims.getClaims().keySet());
    }

    @Test
    void failsClosedWhenTheEnvironmentIsNotSet() {
        GitHubAppJwt jwt = new GitHubAppJwt(credentials(Map.of()), CLOCK);

        AnalysisException e = assertThrows(AnalysisException.class, jwt::create);

        assertEquals(ErrorCode.INTERNAL_ERROR, e.code());
        assertEquals("GitHub App is not configured.", e.getMessage());
    }

    @Test
    void toStringShowsNothing() {
        assertEquals("GitHubAppJwt[redacted]", jwtFor("1").toString());
    }
}
