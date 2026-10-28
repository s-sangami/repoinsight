package com.repoinsight.backend;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import tools.jackson.databind.json.JsonMapper;

/**
 * Serves the git output saved under src/test/resources/parity/&lt;name&gt; (see make_fixtures.py), so the
 * parity test needs no clone. It goes through the same parser as the git CLI source.
 */
final class FixtureHistorySource implements GitHistorySource {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String name;

    FixtureHistorySource(String name) {
        this.name = name;
    }

    @Override
    public ScoringHistory read() throws IOException {
        return GitHistoryParser.withRenames(
                GitHistoryParser.parseLog(gz("log.txt.gz")),
                gz("renames.txt.gz"),
                GitHistoryParser.parseHead(gz("head.txt.gz")));
    }

    /** expected_frontend.json or expected_files.json: the risk.py output the Java port is compared with. */
    Map<?, ?> expected(String file) throws IOException {
        try (InputStream in = resource(file)) {
            return JSON.readValue(in.readAllBytes(), Map.class);
        }
    }

    private String gz(String file) throws IOException {
        try (InputStream in = new GZIPInputStream(resource(file))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private InputStream resource(String file) {
        InputStream in = FixtureHistorySource.class.getResourceAsStream("/parity/" + name + "/" + file);
        if (in == null) {
            throw new IllegalStateException("Missing test resource parity/" + name + "/" + file);
        }
        return in;
    }
}
