package com.av.pixel.content;

import com.av.pixel.content.draft.Effect;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The expected answers come from the app's own search. The admin page tests its search with the same file. */
class AppSearchTest {

    @TestFactory
    List<DynamicTest> findsTheSameAsTheApp () throws IOException {
        JsonNode file = ContentJson.read(new String(Fixture.file("search-cases.json"), StandardCharsets.UTF_8));
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : file.get("cases")) {
            List<Effect> effects = new ArrayList<>();
            file.get("sets").get(one.get("set").asText()).fields().forEachRemaining(effect ->
                    effects.add(ContentJson.convert(effect.getValue(), Effect.class, effect.getKey()).setId(effect.getKey())));
            List<String> expected = new ArrayList<>();
            one.get("found").forEach(id -> expected.add(id.asText()));
            tests.add(DynamicTest.dynamicTest(one.get("set").asText() + ": " + one.get("text").asText(),
                    () -> assertEquals(expected, AppSearch.find(effects, one.get("text").asText()).stream().map(Effect::getId).toList())));
        }
        assertTrue(tests.size() > 80, "only " + tests.size());
        return tests;
    }

    @Test
    void aDraftWithNothingInItStopsNothing () {
        assertEquals(1, AppSearch.find(List.of(new Effect().setSearch(null)), "picture").size());
        assertEquals(List.of(), AppSearch.find(List.of(new Effect()), null));
    }
}
