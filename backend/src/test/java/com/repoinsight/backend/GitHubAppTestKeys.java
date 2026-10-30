package com.repoinsight.backend;

import java.io.IOException;
import java.io.StringWriter;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;

/**
 * Throw-away RSA keys generated for each test run, never read from or written to disk. The PKCS#1
 * encoding is produced by BouncyCastle (test scope only), independently of the code under test.
 */
final class GitHubAppTestKeys {

    /** One 2048-bit pair for the whole run; generating a key is the slow part. */
    static final KeyPair PAIR = generate(2048);

    private GitHubAppTestKeys() {
    }

    static KeyPair generate(int bits) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAPrivateKey privateKey() {
        return (RSAPrivateKey) PAIR.getPrivate();
    }

    static RSAPublicKey publicKey() {
        return (RSAPublicKey) PAIR.getPublic();
    }

    /** -----BEGIN PRIVATE KEY----- */
    static String pkcs8Pem() {
        return pkcs8Pem(PAIR);
    }

    static String pkcs8Pem(KeyPair pair) {
        return pem("PRIVATE KEY", pair.getPrivate().getEncoded());
    }

    /** -----BEGIN RSA PRIVATE KEY-----, the form GitHub issues. */
    static String pkcs1Pem() {
        return pkcs1Pem(PAIR);
    }

    static String pkcs1Pem(KeyPair pair) {
        try {
            byte[] pkcs1 = PrivateKeyInfo.getInstance(pair.getPrivate().getEncoded())
                    .parsePrivateKey().toASN1Primitive().getEncoded();
            return pem("RSA PRIVATE KEY", pkcs1);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String publicKeyPem() {
        return pem("PUBLIC KEY", PAIR.getPublic().getEncoded());
    }

    /** The base64 lines between the header and footer: what must never show up in a log or message. */
    static String body(String pem) {
        return pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s+", "");
    }

    /** A recognizable slice of the key material, long enough that it cannot appear by chance. */
    static String fingerprint(String pem) {
        String body = body(pem);
        return body.substring(40, 80);
    }

    private static String pem(String type, byte[] der) {
        StringWriter out = new StringWriter();
        try (PemWriter writer = new PemWriter(out)) {
            writer.writeObject(new PemObject(type, der));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toString();
    }
}
