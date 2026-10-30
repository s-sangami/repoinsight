package com.repoinsight.backend;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * The short-lived JWT that authenticates the app itself to GitHub: RS256, iss = app id, issued 60 s
 * in the past to absorb clock drift, and expiring 9 minutes from now (GitHub allows at most 10).
 * A new one is made for every use; it is never stored or logged.
 */
@Component
public class GitHubAppJwt {

    static final Duration BACKDATE = Duration.ofSeconds(60);
    static final Duration LIFETIME = Duration.ofMinutes(9);

    private final GitHubAppCredentials credentials;
    private final Clock clock;

    @Autowired
    public GitHubAppJwt(GitHubAppCredentials credentials) {
        this(credentials, Clock.systemUTC());
    }

    GitHubAppJwt(GitHubAppCredentials credentials, Clock clock) {
        this.credentials = credentials;
        this.clock = clock;
    }

    public String create() {
        long appId = credentials.appId(); // fails closed when the environment is not set up
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(String.valueOf(appId))
                .issueTime(Date.from(now.minus(BACKDATE)))
                .expirationTime(Date.from(now.plus(LIFETIME)))
                .build();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
        try {
            jwt.sign(new RSASSASigner(credentials.privateKey()));
        } catch (JOSEException e) {
            // not chained: nothing from the signer should reach a log or a response
            throw new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub App authentication failed.");
        }
        return jwt.serialize();
    }

    @Override
    public String toString() {
        return "GitHubAppJwt[redacted]";
    }
}
