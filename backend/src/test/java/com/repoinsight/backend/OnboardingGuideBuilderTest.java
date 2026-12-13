package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OnboardingGuideBuilderTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode result() {
        return JSON.readTree("""
                {"files":[
                  {"path":"src/a.py","riskScore":90,"riskLevel":"high","reliable":true,"reasons":["changes often","tightly coupled"],
                   "ownership":[{"author":"Ann","percent":60},{"author":"Others","percent":40}],"coChanged":["src/b.py"]},
                  {"path":"src/b.py","riskScore":90,"riskLevel":"high","reliable":true,"reasons":[],
                   "ownership":[{"author":"Ann","percent":81.5},{"author":"Bob","percent":18.5}],"coChanged":[]},
                  {"path":"src/c.py","riskScore":50.5,"riskLevel":"medium","reliable":false,"reasons":["one owner"],
                   "ownership":[{"author":"dependabot[bot]","percent":80},{"author":"Bob","percent":20}],"coChanged":[]},
                  {"path":"src/d.py","riskScore":70,"riskLevel":"high","reliable":true,"reasons":[],
                   "ownership":[{"author":"(bots only)","percent":100}],"coChanged":[]},
                  {"path":"src/e.py","riskLevel":"low","ownership":[]},
                  {"riskScore":99,"ownership":[]}
                ]}""");
    }

    private static List<String> paths(List<OnboardingResponse.RiskyFile> files) {
        return files.stream().map(OnboardingResponse.RiskyFile::path).collect(Collectors.toList());
    }

    @Test
    void riskyFilesAreTheTopScoresWithTiesInStoredOrderAndUnusableEntriesSkipped() {
        List<OnboardingResponse.RiskyFile> files = OnboardingGuideBuilder.riskyFiles(result(), 10);

        // e.py has no score and the last entry has no path
        assertEquals(List.of("src/a.py", "src/b.py", "src/d.py", "src/c.py"), paths(files));
        assertEquals(List.of("src/a.py", "src/b.py"), paths(OnboardingGuideBuilder.riskyFiles(result(), 2)));
    }

    @Test
    void copiesTheStoredNumbersAndNamesWithoutChangingThem() {
        OnboardingResponse.RiskyFile a = OnboardingGuideBuilder.riskyFiles(result(), 10).get(0);

        assertEquals(90.0, a.riskScore());
        assertEquals("high", a.riskLevel());
        assertTrue(a.reliable());
        assertEquals(List.of("changes often", "tightly coupled"), a.reasons());
        assertEquals("Ann", a.topOwner());
        assertEquals(60.0, a.ownership().get(0).percent());
        assertEquals(List.of("src/b.py"), a.coChanged());
        assertFalse(OnboardingGuideBuilder.riskyFiles(result(), 10).get(3).reliable()); // c.py
    }

    @Test
    void whoToAskCountsEachFileOnceForItsPersonOwnerAndSkipsBots() {
        List<OnboardingResponse.WhoToAsk> ask =
                OnboardingGuideBuilder.whoToAsk(OnboardingGuideBuilder.riskyFiles(result(), 10), 5);

        // a, b -> Ann; c -> Bob (the bot is skipped); d -> nobody ("(bots only)")
        assertEquals(2, ask.size());
        assertEquals("Ann", ask.get(0).author());
        assertEquals(List.of("src/a.py", "src/b.py"), ask.get(0).files());
        assertEquals("Bob", ask.get(1).author());
        assertEquals(List.of("src/c.py"), ask.get(1).files());
    }

    @Test
    void whoToAskBreaksTiesByNameAndHonoursTheLimit() {
        JsonNode r = JSON.readTree("""
                {"files":[
                  {"path":"1.py","riskScore":9,"ownership":[{"author":"zed","percent":50}]},
                  {"path":"2.py","riskScore":8,"ownership":[{"author":"Amy","percent":50}]},
                  {"path":"3.py","riskScore":7,"ownership":[{"author":"bob","percent":50}]}]}""");
        List<OnboardingResponse.RiskyFile> files = OnboardingGuideBuilder.riskyFiles(r, 10);

        assertEquals(List.of("Amy", "bob", "zed"), OnboardingGuideBuilder.whoToAsk(files, 5).stream()
                .map(OnboardingResponse.WhoToAsk::author).toList());
        assertEquals(1, OnboardingGuideBuilder.whoToAsk(files, 1).size());
    }

    @Test
    void anEmptyResultGivesEmptyListsNotNulls() {
        JsonNode empty = JSON.readTree("{}");

        assertEquals(List.of(), OnboardingGuideBuilder.riskyFiles(empty, 10));
        assertEquals(List.of(), OnboardingGuideBuilder.whoToAsk(List.of(), 5));
    }

    @Test
    void markdownPresentsTheOverviewTheRiskyFilesAndWhoToAsk() {
        List<OnboardingResponse.RiskyFile> files = OnboardingGuideBuilder.riskyFiles(result(), 10);
        String md = OnboardingGuideBuilder.markdown("o/r", "A demo project.", files,
                OnboardingGuideBuilder.whoToAsk(files, 5));

        assertTrue(md.startsWith("# Onboarding guide for o/r\n"));
        assertTrue(md.contains("## Overview\n\nA demo project."));
        assertTrue(md.contains("1. `src/a.py` - risk 90 (high). changes often; tightly coupled. Top owner: Ann (60%)."), md);
        assertTrue(md.contains("4. `src/c.py` - risk 50.5 (medium). Little history, so the score is less reliable. one owner."), md);
        assertTrue(md.contains("- **Ann**: `src/a.py`, `src/b.py`"), md);
        assertTrue(md.contains("- **Bob**: `src/c.py`"), md);
        assertTrue(md.endsWith("_" + OnboardingGuideBuilder.NOTE + "_\n"));
    }

    @Test
    void markdownSaysSoWhenThereIsNoOverviewScoredFileOrOwner() {
        String md = OnboardingGuideBuilder.markdown("o/r", null, List.of(), List.of());

        assertTrue(md.contains("_No overview is available for this repository yet._"));
        assertTrue(md.contains("_No scored files were found._"));
        assertTrue(md.contains("_No clear owners were found for these files._"));
        assertTrue(md.contains(OnboardingGuideBuilder.NOTE));
    }

    @Test
    void aBacktickInAPathCannotBreakOutOfTheInlineCode() {
        JsonNode r = JSON.readTree("{\"files\":[{\"path\":\"we`ird.py\",\"riskScore\":5,\"ownership\":[]}]}");
        String md = OnboardingGuideBuilder.markdown("o/r", "x", OnboardingGuideBuilder.riskyFiles(r, 10), List.of());

        assertTrue(md.contains("`we'ird.py`"), md);
    }
}
