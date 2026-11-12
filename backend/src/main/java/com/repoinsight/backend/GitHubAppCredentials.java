package com.repoinsight.backend;

import java.io.ByteArrayOutputStream;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The GitHub App id and private key, read only from the process environment (GITHUB_APP_ID and
 * GITHUB_APP_PRIVATE_KEY), never from application.properties, so a secrets manager can inject them.
 * Read on first use, not at startup, so an app without GitHub credentials still starts. A missing
 * or unusable value fails closed with a flat INTERNAL_ERROR whose message names nothing of the value.
 *
 * <p>Nothing in this class, its messages or its logs contains the key or any part of it.
 */
@Component
public class GitHubAppCredentials {

    static final String APP_ID_VARIABLE = "GITHUB_APP_ID";
    static final String PRIVATE_KEY_VARIABLE = "GITHUB_APP_PRIVATE_KEY";
    static final int MIN_KEY_BITS = 2048;

    private static final Logger log = LoggerFactory.getLogger(GitHubAppCredentials.class);

    // PKCS#8 pieces for wrapping a PKCS#1 key: version 0, then AlgorithmIdentifier { rsaEncryption, NULL }
    private static final byte[] PKCS8_VERSION = {0x02, 0x01, 0x00};
    private static final byte[] RSA_ALGORITHM = {0x30, 0x0D, 0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86,
            (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01, 0x05, 0x00};

    private record Loaded(long appId, PrivateKey privateKey) {}

    private final Function<String, String> env;
    private volatile Loaded loaded;

    @Autowired
    public GitHubAppCredentials() {
        this(System::getenv);
    }

    GitHubAppCredentials(Function<String, String> env) {
        this.env = env;
    }

    public long appId() {
        return loaded().appId();
    }

    PrivateKey privateKey() {
        return loaded().privateKey();
    }

    @Override
    public String toString() {
        return "GitHubAppCredentials[redacted]";
    }

    private Loaded loaded() {
        Loaded current = loaded;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (loaded == null) {
                loaded = load(); // a failure is not cached, so fixing the environment needs no special handling
            }
            return loaded;
        }
    }

    private Loaded load() {
        String idValue = env.apply(APP_ID_VARIABLE);
        String keyValue = env.apply(PRIVATE_KEY_VARIABLE);
        if (idValue == null || idValue.isBlank()) {
            throw notConfigured(APP_ID_VARIABLE + " is not set.");
        }
        if (keyValue == null || keyValue.isBlank()) {
            throw notConfigured(PRIVATE_KEY_VARIABLE + " is not set.");
        }
        long appId;
        try {
            appId = Long.parseLong(idValue.trim());
        } catch (NumberFormatException e) {
            throw notConfigured(APP_ID_VARIABLE + " is not a number.");
        }
        if (appId <= 0) {
            throw notConfigured(APP_ID_VARIABLE + " is not a positive number.");
        }
        PrivateKey key = parsePem(keyValue);
        if (key == null) {
            throw notConfigured(PRIVATE_KEY_VARIABLE + " is not a usable RSA private key of at least "
                    + MIN_KEY_BITS + " bits in PKCS#1 or PKCS#8 PEM form.");
        }
        return new Loaded(appId, key);
    }

    private static AnalysisException notConfigured(String detail) {
        log.error("GitHub App credentials are not usable: {}", detail); // names the variable, never a value
        return new AnalysisException(ErrorCode.INTERNAL_ERROR, "GitHub App is not configured.");
    }

    /**
     * A PKCS#1 (BEGIN RSA PRIVATE KEY, what GitHub issues) or PKCS#8 (BEGIN PRIVATE KEY) PEM, with real
     * line breaks or literal backslash-n sequences. Returns null for anything else, without saying why.
     */
    static PrivateKey parsePem(String pem) {
        String text = pem.replace("\\r", "").replace("\\n", "\n").trim();
        boolean pkcs1;
        String begin;
        String end;
        if (text.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
            pkcs1 = true;
            begin = "-----BEGIN RSA PRIVATE KEY-----";
            end = "-----END RSA PRIVATE KEY-----";
        } else if (text.startsWith("-----BEGIN PRIVATE KEY-----")) {
            pkcs1 = false;
            begin = "-----BEGIN PRIVATE KEY-----";
            end = "-----END PRIVATE KEY-----";
        } else {
            return null; // includes encrypted keys and public keys
        }
        if (!text.endsWith(end)) {
            return null;
        }
        String body = text.substring(begin.length(), text.length() - end.length()).replaceAll("\\s+", "");
        byte[] der = null;
        byte[] pkcs8 = null;
        try {
            der = Base64.getDecoder().decode(body);
            pkcs8 = pkcs1 ? wrapPkcs1(der) : der;
            if (!(KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8))
                    instanceof RSAPrivateKey key)) {
                return null;
            }
            return key.getModulus().bitLength() >= MIN_KEY_BITS ? key : null;
        } catch (Exception e) {
            return null; // deliberately not logged or chained: parser messages are not worth the risk
        } finally {
            if (der != null) {
                Arrays.fill(der, (byte) 0);
            }
            if (pkcs8 != null) {
                Arrays.fill(pkcs8, (byte) 0);
            }
        }
    }

    /** PrivateKeyInfo ::= SEQUENCE { INTEGER 0, AlgorithmIdentifier, OCTET STRING { RSAPrivateKey } } */
    private static byte[] wrapPkcs1(byte[] pkcs1) {
        byte[] octets = derElement(0x04, pkcs1);
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        inner.writeBytes(PKCS8_VERSION);
        inner.writeBytes(RSA_ALGORITHM);
        inner.writeBytes(octets);
        Arrays.fill(octets, (byte) 0);
        byte[] content = inner.toByteArray();
        byte[] result = derElement(0x30, content);
        Arrays.fill(content, (byte) 0);
        return result;
    }

    private static byte[] derElement(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int length = content.length;
        if (length < 0x80) {
            out.write(length);
        } else {
            int bytes = (Integer.SIZE - Integer.numberOfLeadingZeros(length) + 7) / 8;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) {
                out.write(length >> (8 * i));
            }
        }
        out.writeBytes(content);
        return out.toByteArray();
    }
}
