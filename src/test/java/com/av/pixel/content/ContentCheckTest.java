package com.av.pixel.content;

import com.av.pixel.content.ContentCheck.Price;
import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.exception.Error;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentCheckTest {

    private static final LocalDateTime NOW = LocalDateTime.parse("2027-01-10T12:00");

    @Test
    void correctContentPasses () {
        assertEquals(List.of(), errors(Fixture.json()));
        assertEquals(List.of(), errors(party()));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            /effects/0/credits                        | 20               | % is left
            /models/0/tiers/0/credits                 | 20               | % is left
            /effects/3/form/1/options/0/credits       | 90               | % is left
            /effects/3/recipe/variants                | []               | small: only
            /effects/3/credits                        | 150              | no option costs the normal price
            /effects/0/title                          | ""               | title must have
            /effects/0/group                          | "C"              | no group C
            /effects/0/kind                           | "video"          | does not make a video
            /effects/3/seconds                        | null             | needs its length
            /effects/0/recipe                         | null             | no recipe
            /effects/0/recipe/steps/0/model           | "nobody"         | no ready model nobody
            /effects/0/recipe/steps/0/tier            | "huge"           | with tier huge
            /effects/0/recipe/steps/0/images          | ["photo2"]       | uses the picture photo2
            /effects/0/recipe/steps/0/images          | []               | never used
            /effects/0/recipe/steps/0/endImage        | "photo"          | takes no last frame
            /effects/0/recipe/steps/0/clip            | "ref/dance"      | takes no clip
            /effects/0/recipe/steps/0/prompt          | "a {{colour}} b" | {{colour}}
            /effects/0/recipe/steps/0/prompt          | ""               | Effect one, step 1: the prompt is empty
            /effects/0/recipe/steps/0/prompt          | null             | Effect one, step 1: the prompt is empty
            /effects/0/recipe/texts                   | {}               | no text for style oil
            /effects/0/recipe/timeLimitSeconds        | 0                | time limit
            /effects/0/free                           | true             | own recipe
            /effects/0/form/0/type                    | "hologram"       | does not know the type hologram
            /effects/0/form/0/v                       | 2                | does not know version 2
            /effects/0/form/1/key                     | "photo"          | used twice
            /effects/0/form/1/options/1               | null             | 2 to 12 options
            /effects/3/form/1/options/0/credits       | null             | every option has a price or none
            /models/0/endpoint                        | null             | cannot use a photo
            /models/0/photoField                      | null             | photoField
            /models/0/photoField                      | null             | takes at most 0 photos
            /models/0/provider                        | "unknown"        | does not know the provider
            /models/0/shapes                          | []               | at least one shape
            /models/1/tiers/0/seconds                 | null             | a video its length
            /home/sections/0/type                     | "carousel"       | does not know the type carousel
            /home/sections/2/v                        | 2                | version 2
            /home/sections/2/data/items/0             | "gone"           | no ready effect gone
            /home/sections/2/data/items/0             | "two"            | twice
            /home/sections/2/data/colour              | "red"            | has no field colour
            /home/sections/2/data/title               | null             | title is missing
            /home/sections/2/data/card                | "round"          | must be one of
            /home/sections/2/id                       | "row-2"          | used twice
            /home/sections/0                          | null             | exactly one hero
            /home/sections/2                          | null             | at least 3 rows
            /home/sections/2/show                     | {"minApp":"8.1.0"} | at least 3 rows
            /home/sections/2/show                     | {"who":["paid"]} | Home: for new users
            /home/sections/2/show                     | {"who":["vip"]}  | who must be
            /home/sections/2/show                     | {"from":"soon"}  | must look like
            /home/sections/2/data/title               | "Only €1"        | amount of money
            /home/sections/2/data/title               | "From {price}"   | only a credits section
            /store/packs/0/line                       | "Just $1"        | amount of money
            /store/packs/0/credits                    | 150              | but the server gives 140
            /effects/0/form/0/optional                | true             | a photo cannot be optional
            /effects/0/form/1/options/0/picture       | "ref/dance"      | no picture that phones can open
            /effects/0/recipe/steps/0/settings        | {"resolution":"1080P"} | belongs in a tier
            /models/0/ready                           | false            | no ready model painter
            /home/searches                            | ["submarine"]    | finds nothing
            /home/sections/-                          | {"id":"c","type":"compare","data":{"effect":"one"}} | do not show the same scene
            /home/groups/-                            | "Empty"          | it has no effects
            /home/groups/-                            | "Twenty-five letters or so" | the name must have at most 24 characters
            /store/packs                              | []               | no packs
            /store/packs/1/credits                    | 4000             | worse value
            /effects/1/ready                          | false            | no ready effect two
            /store/links/terms                        | "http://example.com/terms" | page terms must begin with https
            /store/links/privacy                      | "https:///privacy" | page privacy must begin with https
            /store/links/help                         | "help"           | page help must begin with https
            /store/links/rules                        | "https://a@example.com" | page rules must begin with https
            /store/links/companies                    | "https://exa mple.com" | page companies must begin with https
            /store/links/app                          | "http://apps.apple.com/app/id1" | page app must begin with https
            """)
    void refuses (String path, String value, String expected) {
        assertRefused(Fixture.with(Fixture.json(), path, value), expected);
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            /campaigns/0/to                     | "2027-02-01T00:00"          | ends before it starts
            /campaigns/0/to                     | "2027-06-01T00:00"          | longer than 60 days
            /campaigns/0/from                   | "7 February"                | must look like
            /campaigns/0/after                  | "nowhere"                   | no section nowhere
            /campaigns/0/look/background        | "#e8b4c4"                   | white text is hard to read
            /campaigns/0/look/accent            | "#3a1a2c"                   | hard to see
            /campaigns/0/look/accent            | "pink"                      | must look like #
            /campaigns/0/look/animation         | "explosion"                 | animation must be
            /campaigns/0/look/header            | "looks/gone"                | no picture looks/gone
            /campaigns/0/sections/0/id          | "row-1"                     | used twice
            /campaigns/0/sections/0/type        | "hero"                      | may not add a hero
            /campaigns/0/sections/0/show        | {"to":"2027-03-01T00:00"}   | outside the festival
            /campaigns/-                        | {"id":"other","ready":true,"name":"Other","from":"2027-02-10T00:00","to":"2027-02-20T00:00","after":"hero","look":{"background":"#000000","accent":"#ffffff","second":"#ffffff","animation":"none"}} | overlaps with party
            """)
    void refusesFestivals (String path, String value, String expected) {
        assertRefused(Fixture.with(party(), path, value), expected);
    }

    /** Such as one that copies a movement. It would refuse a prompt. */
    @Test
    void aModelWithoutWordsNeedsNoPrompt () {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/1/recipe/steps/0/prompt", "null");
        assertRefused(json, "Effect two, step 1: the prompt is empty");
        ObjectNode silent = json.at("/models/0").deepCopy();
        silent.put("id", "silent").put("shown", false).putNull("textEndpoint");
        json.withArray("models").add(silent);
        assertEquals(List.of(), errors(Fixture.with(json, "/effects/1/recipe/steps/0/model", "\"silent\"")));
    }

    @Test
    void aSwitchNeedsWordsForWhenItIsOn () {
        ObjectNode json = Fixture.json();
        ((ArrayNode) json.at("/effects/1/form")).add(ContentJson.read("{\"type\":\"switch\",\"key\":\"hat\",\"label\":\"With a hat\"}"));
        Fixture.with(json, "/effects/1/recipe/steps/0/prompt", "\"paint {{hat}}\"");
        assertRefused(json, "Effect two, step 1: there is no text for hat true");
        Fixture.with(json, "/effects/1/recipe/texts", "{\"hat\":{\"true\":\"with a hat\"}}");
        assertEquals(List.of(), errors(json));
    }

    @ParameterizedTest
    @CsvSource({"effect:one,true", "group:B,true", "page:credits,true", "model:mover,true", "model:gone,false", "effect:gone,false", "https://evil.example,false", "page:admin,false", "one,false"})
    void linksOnlyLeadToPlacesInTheApp (String link, boolean fine) {
        ObjectNode json = Fixture.with(Fixture.json(), "/home/sections/-",
                "{\"id\":\"banner\",\"type\":\"banner\",\"data\":{\"title\":\"New\",\"picture\":\"looks/party\",\"button\":\"Try it\",\"link\":\"" + link + "\"}}");
        assertEquals(fine, errors(json).isEmpty(), errors(json).toString());
    }

    @Test
    void aClipOfTheUserPasses () {
        assertEquals(List.of(), errors(Fixture.withClip()));
        String catalog = ContentBuilder.build(Fixture.content(Fixture.withClip()), NOW).get(ContentBuilder.CATALOG);
        assertTrue(catalog.contains("{\"type\":\"clip\",\"v\":1,\"key\":\"moves\",\"label\":\"A dance to copy\",\"subject\":\"person\",\"frame\":\"full\",\"max\":5}"), catalog);
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            /effects/3/form/2/max                 | null               | max must be 4 to 10 seconds
            /effects/3/form/2/max                 | 3                  | max must be 4 to 10 seconds
            /effects/3/form/2/max                 | 11                 | max must be 4 to 10 seconds
            /effects/3/form/2/subject             | "pet"              | subject must be person
            /effects/3/form/2/frame               | null               | frame must be
            /effects/3/form/2/optional            | true               | a clip cannot be optional
            /effects/3/form/2/options             | [{"id":"a","label":"A"},{"id":"b","label":"B"}] | a clip has no options
            /effects/3/form/2/key                 | "stepclip"         | step
            /effects/3/form/-                     | {"type":"clip","key":"more","label":"More","subject":"person","frame":"full","max":5} | only one clip is possible
            /effects/3/adultsOnly                 | false              | must be for adults only
            /effects/3/form/3/optional            | true               | needs two switches
            /effects/3/form/3/optional            | null               | needs two switches
            /effects/3/form/0                     | null               | needs a photo too
            /effects/3/recipe/steps/0/clip        | null               | never used
            /effects/3/recipe/steps/0/clip        | "photo"            | there is no clip photo in the form
            /effects/3/recipe/steps/0/clip        | "other"            | there is no clip other in the form
            /effects/3/recipe/steps/0/images      | ["photo","moves"]  | uses the picture moves
            /effects/3/recipe/steps/0/endImage    | "moves"            | moves
            /effects/3/recipe/steps/0/prompt      | "copy {{moves}}"   | {{moves}}
            /models/1/clipField                   | null               | takes no clip
            /models/1/tiers/1/seconds             | null               | the tier big needs its seconds
            /models/1/tiers/0/seconds             | null               | the tier small needs its seconds
            """)
    void refusesAWrongClip (String path, String value, String expected) {
        assertRefused(Fixture.with(Fixture.withClip(), path, value), expected);
    }

    @ParameterizedTest
    @CsvSource({"one-face,true", "not-famous,true", "strict,true", "no-face,true", "strict-words,false", "Strict,false", "'',false"})
    void onlyChecksThatAreBuilt (String check, boolean fine) {
        List<String> errors = errors(Fixture.with(Fixture.json(), "/effects/0/checks", "[\"" + check + "\"]"));
        assertEquals(fine ? List.of() : List.of("Effect one: the server does not know the check " + check), errors);
    }

    /** Or somebody sends a child as the pet. A draft may be saved without it, but it never gets live. */
    @Test
    void aVideoOfAPetMustRefuseFaces () {
        String expected = "a video of a pet needs the check no-face";
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/3/form/0/subject", "\"pet\"");
        assertTrue(ContentCheck.run(Fixture.content(json), true, NOW).problems().getErrors().contains("Effect four: " + expected));
        Fixture.with(json, "/effects/3/checks", "[\"no-face\"]");
        assertTrue(ContentCheck.run(Fixture.content(json), true, NOW).problems().getAll().stream().noneMatch(problem -> problem.what().contains(expected)));
        ObjectNode picture = Fixture.with(Fixture.json(), "/effects/0/form/0/subject", "\"pet\"");
        assertTrue(ContentCheck.run(Fixture.content(picture), true, NOW).problems().getAll().stream().noneMatch(problem -> problem.what().contains(expected)));
    }

    @Test
    void phonesDoNotLearnTheChecks () {
        String all = String.join("", ContentBuilder.build(Fixture.content(Fixture.with(Fixture.json(), "/effects/0/checks", "[\"not-famous\"]")), NOW).values());
        assertFalse(all.contains("checks") || all.contains("not-famous"));
    }

    @Test
    void everythingThatCameLaterPasses () {
        Problems problems = ContentCheck.run(Fixture.content(Fixture.withAll()), false, NOW).problems();
        assertEquals(List.of(), problems.getErrors());
        assertTrue(problems.getWarnings().stream().noneMatch(warning -> warning.contains("season")), problems.getWarnings()::toString);
        Map<String, String> files = ContentBuilder.build(Fixture.content(Fixture.withAll()), NOW);
        JsonNode effects = ContentJson.read(files.get(ContentBuilder.CATALOG)).get("effects");
        assertEquals("[{\"from\":\"2027-01-20T00:00\",\"to\":\"2027-03-01T00:00\"},{\"from\":\"2027-06-01T00:00\",\"to\":\"2027-08-01T00:00\",\"countries\":[\"AU\",\"NZ\"]}]",
                effects.at("/snow/season").toString());
        assertTrue(effects.at("/snow/still").asBoolean());
        assertFalse(effects.get("one").has("season") || effects.get("one").has("still"));
        assertEquals("{\"id\":\"small\",\"label\":\"Small\",\"credits\":140,\"seconds\":5}", effects.at("/four/form/1/options/0").toString());
        JsonNode home = ContentJson.read(files.get(ContentBuilder.HOME));
        assertEquals("{\"from\":\"2027-02-07T00:00\",\"to\":\"2027-02-15T00:00\",\"notIn\":[\"AU\",\"NZ\"]}", home.at("/sections/1/show").toString());
        assertEquals("[\"AU\",\"NZ\"]", home.at("/looks/0/notIn").toString());
        assertFalse(home.has("seasons"), "the dates are in the effects");
        assertFalse(String.join("", files.values()).contains("ref/"));
    }

    /** A section of a festival can be for fewer countries. Then only its own are sent. */
    @Test
    void theCountriesOfASectionWin () {
        ObjectNode json = Fixture.with(Fixture.withAll(), "/campaigns/0/sections/0/show", "{\"countries\":[\"GB\"]}");
        assertEquals(List.of(), errors(json));
        assertEquals("{\"from\":\"2027-02-07T00:00\",\"to\":\"2027-02-15T00:00\",\"countries\":[\"GB\"]}",
                ContentJson.read(ContentBuilder.build(Fixture.content(json), NOW).get(ContentBuilder.HOME)).at("/sections/1/show").toString());
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            /effects/3/still                             | true             | Effect four: only a picture can have still
            /effects/4/season                            | "summer"         | Effect snow: there is no season summer
            /effects/3/form/1/options/0/seconds          | 6                | option small says 6 seconds, but the tier of the last step makes 5
            /effects/3/form/1/options/0/seconds          | null             | either every option has seconds or none
            /effects/3/seconds                           | 6                | the effect says 6 seconds, but its first option 5
            /models/1/tiers/0/seconds                    | 6                | option small says 5 seconds, but the tier of the last step makes 6
            /effects/0/form/1/options/0/seconds          | 5                | form piece style: only the options that change the price of a video
            /effects/0/form/-                            | {"type":"switch","key":"sure","label":"Sure","optional":true} | optional can only be false for a switch
            /effects/3/recipe/music                      | null             | Effect four: it promises music, but nothing adds any
            /effects/3/recipe/music                      | "ref/music/gone" | Effect four, music: there is no private music ref/music/gone
            /effects/3/recipe/music                      | "fx/four/loop"   | there is no private music fx/four/loop
            /effects/0/recipe/music                      | "ref/music/beat" | only a video whose last step copies a clip can have music
            /home/seasons/0/id                           | "Winter"         | Home, season Winter: the id is not valid
            /home/seasons/0/name                         | ""               | season winter: the name is missing
            /home/seasons/0/windows                      | []               | it has no dates
            /home/seasons/0/windows/0/to                 | "2027-01-20T00:00" | it ends before it starts
            /home/seasons/0/windows/0/to                 | "2027-05-01T00:00" | it is longer than 100 days
            /home/seasons/0/windows/0/from               | "winter"         | from must look like
            /home/seasons/0/windows/1/countries          | ["UK"]           | there is no country UK
            /home/seasons/0/windows/1/countries          | ["au"]           | there is no country au
            /home/seasons/0/windows/1/countries          | []               | the list of countries is empty
            /home/seasons/0/windows/1/countries          | ["AU","AU"]      | a country is there twice
            /home/seasons/0/windows/-                    | {"from":"2027-02-01T00:00","to":"2027-02-05T00:00"} | two of its dates overlap in the same country
            /home/seasons/0/windows/-                    | {"from":"2027-07-01T00:00","to":"2027-07-05T00:00","countries":["NZ","FJ"]} | two of its dates overlap in the same country
            /home/seasons/-                              | {"id":"winter","name":"Again","windows":[{"from":"2027-02-01T00:00","to":"2027-02-05T00:00"}]} | two seasons have the same id
            /campaigns/0/countries                       | ["GB"]           | countries or notIn, but not both
            /campaigns/0/notIn                           | ["England"]      | there is no country England
            /campaigns/0/sections/0/show                 | {"countries":["AU"]} | its countries are outside the festival
            /campaigns/0/sections/0/show                 | {"notIn":["AU"]} | its countries are outside the festival
            /home/sections/2/show                        | {"countries":["GB"]} | at least 3 rows
            /home/sections/2/show                        | {"notIn":["GB"]} | at least 3 rows
            /home/sections/2/show                        | {"notIn":[]}     | the list of countries is empty
            """)
    void refusesWhatCameLater (String path, String value, String expected) {
        assertRefused(Fixture.with(Fixture.withAll(), path, value), expected);
    }

    @Test
    void homeIsCompleteWithoutTheSeasons () {
        for (String section : List.of("/home/sections/0/data/items", "/home/sections/4/data/items")) {
            ObjectNode json = Fixture.with(Fixture.withAll(), section, section.contains("/0/") ? "[\"snow\"]" : "[\"two\",\"snow\"]");
            assertRefused(json, "Home: for new users it needs a hero and at least 3 rows that keep enough effects when no season is on");
        }
        assertEquals(List.of(), errors(Fixture.with(Fixture.withAll(), "/home/sections/0/data/items/-", "\"snow\"")));
    }

    private static List<String> warnings (ObjectNode json, String now) {
        return ContentCheck.run(Fixture.content(json), false, LocalDateTime.parse(now)).problems().getWarnings();
    }

    @Test
    void warnsAboutSeasons () {
        assertTrue(warnings(Fixture.with(Fixture.withAll(), "/home/searches", "[\"snow\"]"), "2027-01-10T12:00")
                .contains("Home: the suggested search snow finds nothing outside a season"));
        String over = "Effect snow: its season winter is over everywhere, so nobody can see this effect any more";
        assertFalse(warnings(Fixture.withAll(), "2027-08-01T12:00").contains(over));
        assertTrue(warnings(Fixture.withAll(), "2027-08-03T00:00").contains(over));
        String outside = "Festival party: it shows snow on days or in countries that are outside its season winter";
        assertTrue(warnings(Fixture.with(Fixture.withAll(), "/campaigns/0/notIn", "null"), "2027-01-10T12:00").contains(outside), "Australia has other days");
        assertTrue(warnings(Fixture.with(Fixture.withAll(), "/campaigns/0/to", "\"2027-03-02T00:00\""), "2027-01-10T12:00").contains(outside));
        assertFalse(warnings(Fixture.with(Fixture.with(Fixture.withAll(), "/campaigns/0/to", "\"2027-03-02T00:00\""), "/campaigns/0/sections/0/show",
                "{\"to\":\"2027-03-01T00:00\"}"), "2027-01-10T12:00").contains(outside), "the section is shorter");
        ObjectNode two = Fixture.with(Fixture.withAll(), "/home/seasons/0/windows/0/to", "\"2027-02-10T00:00\"");
        assertTrue(warnings(two, "2027-01-10T12:00").contains(outside));
        Fixture.with(two, "/home/seasons/0/windows/-", "{\"from\":\"2027-02-10T00:00\",\"to\":\"2027-02-20T00:00\"}");
        assertFalse(warnings(two, "2027-01-10T12:00").contains(outside), "one begins when the other ends");
    }

    /** Two looks at the same time need two audiences. */
    @ParameterizedTest(name = "{0} {1} and {2} {3}")
    @CsvSource(delimiter = '|', nullValues = "-", quoteCharacter = '`', textBlock = """
            -         | -           | -         | -           | false
            ["GB"]    | -           | -         | -           | false
            ["GB"]    | -           | ["US"]    | -           | true
            ["GB"]    | -           | ["US","GB"] | -         | false
            ["GB"]    | -           | -         | ["GB","IE"] | true
            -         | ["GB","IE"] | ["IE"]    | -           | true
            -         | ["GB"]      | ["GB","IE"] | -         | false
            -         | ["GB"]      | -         | ["IE"]      | false
            """)
    void looksOfDifferentCountriesMayOverlap (String countries, String notIn, String otherCountries, String otherNotIn, boolean fine) {
        ObjectNode json = party();
        ObjectNode other = json.at("/campaigns/0").deepCopy();
        other.put("id", "other").putArray("sections");
        json.withArray("campaigns").add(other);
        String[] values = {countries, notIn, otherCountries, otherNotIn};
        for (int i = 0; i < 4; i++) {
            if (values[i] != null) {
                Fixture.with(json, "/campaigns/" + i / 2 + "/" + (i % 2 == 0 ? "countries" : "notIn"), values[i]);
            }
        }
        assertEquals(fine ? List.of() : List.of("Festival other: its look overlaps with party"), errors(json));
    }

    @Test
    void aChoiceElsewhereMayNotChangeTheLength () {
        ObjectNode json = Fixture.with(Fixture.withAll(), "/effects/3/form/-",
                "{\"type\":\"choice\",\"key\":\"look\",\"label\":\"Look\",\"options\":[{\"id\":\"plain\",\"label\":\"Plain\"},{\"id\":\"rich\",\"label\":\"Rich\"}]}");
        Fixture.with(json, "/models/1/tiers/-", "{\"id\":\"long\",\"costMicros\":100000,\"seconds\":10}");
        Fixture.with(json, "/effects/3/recipe/variants/-", "{\"key\":\"look\",\"option\":\"rich\",\"step\":1,\"tier\":\"long\"}");
        assertRefused(json, "option small says 5 seconds, but the tier of the last step makes 5 or 10");
    }

    /** Whoever paid for 10 seconds gets no 5 from the backup. */
    @Test
    void theBackupMakesTheLengthThatWasBought () {
        String backup = "[{\"model\":\"mover\",\"tier\":\"%s\",\"prompt\":\"x\",\"images\":[\"photo\"]}]";
        ObjectNode json = Fixture.with(Fixture.with(Fixture.json(), "/effects/3/form/1/options/0/seconds", "5"), "/effects/3/form/1/options/1/seconds", "5");
        Fixture.with(json, "/effects/3/recipe/backup", backup.formatted("small"));
        assertEquals(List.of(), errors(json));
        Fixture.with(json, "/models/1/tiers/-", "{\"id\":\"long\",\"costMicros\":100000,\"seconds\":10}");
        Fixture.with(json, "/effects/3/recipe/backup", backup.formatted("long"));
        assertRefused(json, "Effect four, backup: option small says 5 seconds, but the backup makes 10");
        Fixture.with(json, "/effects/3/recipe/backup", backup.formatted("small"));
        Fixture.with(json, "/effects/3/recipe/variants", "[{\"key\":\"size\",\"option\":\"standard\",\"step\":1,\"tier\":\"long\"}]");
        Fixture.with(json, "/effects/3/form/1/options/1/seconds", "10");
        assertRefused(json, "Effect four, backup: option standard says 10 seconds, but the backup makes 5");
    }

    @Test
    void optionsThatMakeOtherLengthsShouldSayThem () {
        ObjectNode json = Fixture.with(Fixture.json(), "/models/1/tiers/1/seconds", "10");
        assertEquals(List.of(), errors(json));
        assertTrue(warnings(json).contains("Effect four, form piece size: its options make videos of 5 and 10 seconds, but the app shows 5 for all of them"), warnings(json)::toString);
        assertTrue(warnings(Fixture.json()).stream().noneMatch(warning -> warning.contains("its options make")));
    }

    /** The seconds of the tier decide how long the clip of the user is cut. */
    @Test
    void theLengthOfACopiedClipIsInTheApproval () {
        ObjectNode longer = Fixture.with(Fixture.with(Fixture.withClip(), "/models/1/tiers/0/seconds", "4"), "/models/1/tiers/1/seconds", "4");
        assertNotEquals(print(3, Fixture.withClip()), print(3, longer));
        assertEquals(print(3, Fixture.json()), print(3, Fixture.with(Fixture.json(), "/models/1/tiers/0/seconds", "4")), "nothing else is cut to them");
        ObjectNode shorter = Fixture.with(Fixture.withClip(), "/effects/3/form/2/max", "4");
        assertTrue(warnings(shorter).stream().anyMatch(warning -> warning.contains("the tier small makes 5 seconds, but the clip has at most 4")));
        assertTrue(warnings(Fixture.withClip()).stream().noneMatch(warning -> warning.contains("but the clip has at most")));
    }

    /** Nobody checks yet what a user lets a photo say. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            A cake for {{name}}.                    | true
            The sign says "hello" to {{name}}.      | true
            She says: "Hello {{name}}!"             | false
            "One", then "{{name}}"                  | false
            """)
    void theWordsOfAUserAreNotSpoken (String prompt, boolean fine) {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/1/form/-", "{\"type\":\"words\",\"key\":\"name\",\"label\":\"Name\",\"max\":20}");
        ((ObjectNode) json.at("/effects/1/recipe/steps/0")).put("prompt", prompt);
        assertEquals(fine ? List.of() : List.of("Effect two, step 1: the words of the user in {{name}} may not stand between quotes"), errors(json));
    }

    @Test
    void theMusicIsInTheApprovalAndTheRestIsNot () {
        ObjectNode without = Fixture.with(Fixture.withAll(), "/effects/3/recipe/music", "null");
        assertNotEquals(print(3, without), print(3, Fixture.withAll()));
        Content other = Fixture.content(Fixture.withAll());
        other.media().get("ref/music/beat").setKey("media/another.mp4");
        assertNotEquals(print(3, Fixture.withAll()), ContentCheck.fingerprint(other.effects().get("four"), other), "another file under the same name");
        assertEquals(print(1, Fixture.json()), print(4, Fixture.withAll()), "season and still are not about how it looks");
    }

    private static String print (int effect, ObjectNode json) {
        Content content = Fixture.content(json);
        return ContentCheck.fingerprint(content.effects().get(List.of("one", "two", "three", "four", "snow").get(effect)), content);
    }

    /** These were made before there were clips and checks. When one of them changes, every approval of that kind is lost. */
    @Test
    void approvalsFromBeforeStay () {
        assertEquals(List.of("18f17e7f339eb750", "85206a8b4dbb8e7e", "85206a8b4dbb8e7e", "96d8469af50921a9"),
                List.of(print(0, Fixture.json()), print(1, Fixture.json()), print(2, Fixture.json()), print(3, Fixture.json())));
    }

    private static final String SAME_MODEL = "{\"model\":\"mover\",\"tier\":\"%s\",\"prompt\":\"x\",\"images\":[\"photo\"]}";

    @Test
    void onlyTheTiersOfTheRecipeCount () {
        String newTier = "{\"id\":\"huge\",\"label\":\"Huge\",\"costMicros\":900000,\"credits\":900,\"seconds\":10,\"settings\":{\"resolution\":\"2160p\"}}";
        assertEquals(print(3, Fixture.json()), print(3, Fixture.with(Fixture.json(), "/models/1/tiers/-", newTier)), "nobody uses it");
        String[][] places = {{"/effects/3/recipe/steps", "[" + SAME_MODEL.formatted("huge") + "]"}, {"/effects/3/recipe/backup", "[" + SAME_MODEL.formatted("huge") + "]"},
                {"/effects/3/recipe/free", "[" + SAME_MODEL.formatted("huge") + "]"},
                {"/effects/3/recipe/variants", "[{\"key\":\"size\",\"option\":\"small\",\"step\":1,\"tier\":\"huge\"}]"}};
        for (String[] place : places) {
            String before = print(3, Fixture.with(Fixture.with(Fixture.json(), "/models/1/tiers/-", newTier), place[0], place[1]));
            String after = print(3, Fixture.with(Fixture.with(Fixture.json(), "/models/1/tiers/-", newTier.replace("2160p", "1440p")), place[0], place[1]));
            assertNotEquals(before, after, place[0]);
        }
    }

    @Test
    void twoStepsWithOneModelCountBothTheirTiers () {
        String steps = "[" + SAME_MODEL.formatted("small") + "," + SAME_MODEL.formatted("big") + "]";
        String before = print(3, Fixture.with(Fixture.with(Fixture.json(), "/effects/3/recipe/steps", steps), "/effects/3/recipe/variants", "[]"));
        for (int tier = 0; tier < 2; tier++) {
            ObjectNode json = Fixture.with(Fixture.with(Fixture.json(), "/effects/3/recipe/steps", steps), "/effects/3/recipe/variants", "[]");
            assertNotEquals(before, print(3, Fixture.with(json, "/models/1/tiers/" + tier + "/settings", "{\"resolution\":\"other\"}")), "tier " + tier);
        }
    }

    @Test
    void aVariantOfAStepThatIsNotThereIsNoCrash () {
        for (int step : new int[]{0, 2, -1, 99}) {
            print(3, Fixture.with(Fixture.json(), "/effects/3/recipe/variants/0/step", String.valueOf(step)));
        }
        print(3, Fixture.with(Fixture.json(), "/effects/3/recipe/variants/0/tier", "null"));
    }

    @Test
    void checksAndTheClipAreInTheApproval () {
        String before = print(0, Fixture.json());
        assertEquals(before, print(0, Fixture.with(Fixture.json(), "/effects/0/checks", "[]")), "none is as before");
        String strict = print(0, Fixture.with(Fixture.json(), "/effects/0/checks", "[\"strict\",\"one-face\"]"));
        assertNotEquals(before, strict);
        assertEquals(strict, print(0, Fixture.with(Fixture.json(), "/effects/0/checks", "[\"one-face\",\"strict\"]")), "the order says nothing");
        assertNotEquals(print(3, Fixture.withClip()), print(3, Fixture.with(Fixture.withClip(), "/effects/3/recipe/steps/0/clip", "\"ref/dance\"")));
    }

    @Test
    void aFestivalThatIsOverIsLeftOut () {
        Content content = Fixture.content(party());
        LocalDateTime later = LocalDateTime.parse("2027-02-17T00:00");
        assertTrue(ContentCheck.run(content, false, later).problems().isFine());
        assertFalse(ContentBuilder.build(content, later).get(ContentBuilder.HOME).contains("party"));
        assertTrue(ContentBuilder.build(content, NOW).get(ContentBuilder.HOME).contains("\"show\":{\"from\":\"2027-02-07T00:00\",\"to\":\"2027-02-15T00:00\"}"));
    }

    @Test
    void liveNeedsApprovedEffectsAndAChangeTakesTheApprovalAway () {
        Content content = Fixture.content(Fixture.json());
        assertEquals(4, ContentCheck.run(content, true, NOW).problems().getErrors().size());
        content.effects().values().forEach(effect -> effect.setTestedRecipe(ContentCheck.fingerprint(effect, content)));
        assertTrue(ContentCheck.run(content, true, NOW).problems().isFine());

        content.models().get("mover").tier("big").getSettings().put("resolution", "other");
        Effect one = content.effects().get("one");
        one.getRecipe().getSteps().getFirst().setPrompt("changed {{style}}");
        assertEquals(List.of("Effect one: nobody has approved a real result of this recipe yet", "Effect four: nobody has approved a real result of this recipe yet"),
                ContentCheck.run(content, true, NOW).problems().getErrors());
    }

    private static List<String> one (String part, String id, ObjectNode json) {
        return ContentCheck.one(part, id, Fixture.content(json), false, NOW).stream().filter(Problem::error)
                .map(problem -> problem.where() + ": " + problem.what()).toList();
    }

    @Test
    void oneRecordIsCheckedAsIfItWereReady () {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/0/ready", "false");
        Fixture.with(json, "/effects/1/title", "\"\"");
        assertEquals(List.of(), one("effects", "one", json), "problems of others are left out");
        assertEquals(List.of("Effect two: the title must have 1 to 28 characters"), one("effects", "two", json));
        Fixture.with(json, "/effects/0/recipe/steps/0/prompt", "\"{{colour}}\"");
        assertEquals(List.of("Effect one, step 1: the prompt asks for {{colour}}, which is not in the form"), one("effects", "one", json));
        assertEquals(List.of(), one("models", "painter", json));
        assertEquals(List.of(), one("store", null, json));
        assertTrue(one("home", null, json).contains("Section row-1: there is no ready effect one"));
        assertEquals(List.of("Links: the address of the page terms must begin with https:// and a name"),
                one("store", null, Fixture.with(json, "/store/links/terms", "\"x\"")));
    }

    @Test
    void aFestivalIsComparedWithTheOthers () {
        assertEquals(List.of(), one("campaigns", "party", Fixture.json()));
        ObjectNode json = party();
        ObjectNode second = json.at("/campaigns/0").deepCopy();
        second.put("id", "second").put("ready", false).put("from", "2027-02-14T00:00").put("to", "2027-02-20T00:00");
        json.withArray("campaigns").add(second);
        List<String> expected = List.of("Section party-row: the id is used twice", "Festival %s: its look overlaps with %s");
        assertEquals(expected.stream().map(line -> line.formatted("second", "party")).toList(), one("campaigns", "second", json));
        second.put("ready", true);
        assertEquals(expected.stream().map(line -> line.formatted("party", "second")).toList(), one("campaigns", "party", json));
        second.put("from", "soon");
        assertEquals(List.of("Festival second: from must look like 2027-02-07T00:00"), one("campaigns", "second", json));
        ((ObjectNode) json.at("/campaigns/0")).putNull("sections");
        assertEquals(List.of("Festival party: something in it is missing or empty that may not be"), one("campaigns", "party", json));
    }

    @Test
    void pricesAreShownWhileTheRestIsStillWrong () {
        ObjectNode json = Fixture.with(Fixture.with(Fixture.json(), "/effects/3/title", "\"\""), "/effects/3/group", "\"nowhere\"");
        Content content = Fixture.content(json);
        assertEquals(List.of(new Price("small", 140, 145000, 62), new Price("standard", 200, 230000, 60)), ContentCheck.prices(content.effects().get("four"), content));
        assertEquals(List.of(new Price(null, 45, 50000, 62)), ContentCheck.prices(content.effects().get("one"), content));
        assertEquals(List.of(new Price("small", 140, 145000, 62), new Price("big", 200, 230000, 60)), ContentCheck.prices(content.models().get("mover"), content));
        content.effects().get("one").getRecipe().getSteps().getFirst().setModel("nobody");
        assertEquals(List.of(), ContentCheck.prices(content.effects().get("one"), content));
        assertEquals(List.of(), ContentCheck.prices(new Effect(), content));
    }

    /** The page finds the field by the beginning of the place. */
    @Test
    void everyPlaceBeginsWithSomethingThePageKnows () {
        Pattern places = Pattern.compile("((Effect|Model|Festival|Section|Pack) [^,]*|Group .*|Home|Credits page|Links)(, .+)?");
        List<String> paths = new ArrayList<>();
        collect(Fixture.withAll(), "", paths);
        int found = 0;
        for (String path : paths) {
            for (String value : List.of("null", "\"\"", "-7")) {
                try {
                    for (Problem problem : ContentCheck.run(Fixture.content(replace(Fixture.withAll(), path, value)), true, NOW).problems().getAll()) {
                        assertTrue(places.matcher(problem.where()).matches(), problem.toString());
                        found++;
                    }
                } catch (Error | NullPointerException refusedWhenSaving) {
                    // Nobody can have such a draft
                }
            }
        }
        assertTrue(found > 1000, "only " + found);
    }

    @Test
    void theRulesForThePage () throws Exception {
        JsonNode rules = new ObjectMapper().valueToTree(ContentRules.view());
        assertEquals("{\"title\":{\"kind\":\"text\",\"required\":true,\"max\":30},"
                + "\"card\":{\"kind\":\"word\",\"required\":true,\"words\":[\"normal\",\"slim\",\"tall\",\"wide\"]},"
                + "\"items\":{\"kind\":\"effects\",\"required\":true,\"min\":2,\"max\":12},\"seeAll\":{\"kind\":\"group\",\"required\":false}}", rules.at("/sections/row").toString());
        assertEquals("{}", rules.at("/sections/chips").toString());
        assertEquals(ContentRules.SECTION_TYPES.size(), rules.get("sections").size());
        assertEquals("[\"choice\",\"clip\",\"photo\",\"quality\",\"shape\",\"styles\",\"switch\",\"words\"]", rules.get("pieces").toString());
        assertEquals("[\"no-face\",\"not-famous\",\"one-face\",\"strict\"]", rules.get("checks").toString());
        assertEquals("[\"all\",\"new\",\"paid\",\"unpaid\"]", rules.get("who").toString());
        assertEquals("[\"account\",\"credits\",\"library\",\"write\"]", rules.get("pages").toString());
        assertEquals("[\"aspect_ratio\",\"negative_prompt\",\"seed\"]", rules.get("stepSettings").toString());
        assertEquals(7, rules.get("animations").size());
        assertTrue(rules.get("countries").size() > 200 && rules.get("countries").toString().contains("\"GB\",\"GD\""));
        assertEquals(60, rules.get("lowestPercent").asInt());
        // The list of pieces is the same as in the check
        for (String type : ContentRules.PIECES) {
            Problems problems = new Problems();
            ContentRules.checkForm("x", List.of(new FormPiece().setType(type)), Fixture.content(Fixture.json()), problems);
            assertTrue(problems.getErrors().stream().noneMatch(error -> error.contains("does not know the type")), type);
        }
    }

    @Test
    void aSuggestedSearchIsFoundAsInTheApp () {
        assertEquals(List.of(), errors(Fixture.with(Fixture.json(), "/home/searches", "[\"thre\",\"videos\",\"lnie three\"]")));
        assertRefused(Fixture.with(Fixture.json(), "/home/searches", "[\"hree\",\"ine\"]"), "search ine finds nothing");
    }

    /** Whatever is added to a draft later, these must not reach a phone. */
    @Test
    void phonesNeverGetPromptsSuppliersOrCosts () {
        String all = String.join("", ContentBuilder.build(Fixture.content(Fixture.withAll()), NOW).values());
        for (String secret : List.of("SECRET", "secret-supplier", "recipe", "costMicros", "usdCents", "tested", "provider", "endpoint", "Field", "in oil", "ref/", "settings")) {
            assertFalse(all.contains(secret), secret);
        }
    }

    @Test
    void aModelTellsTheAppHowToDrawItsPage () {
        ObjectNode json = Fixture.with(Fixture.json(), "/models/-", """
                {"id":"wizard-9","name":"Wizard 9","line":"Brand new","badge":"New","ready":true,"provider":"fal","textEndpoint":"new/wizard","kind":"video","shown":true,"maxWords":300,
                 "shapes":[{"id":"round","label":"Round","settings":{"form":"round"}}],"tiers":[{"id":"long","label":"Long","costMicros":300000,"credits":260,"seconds":12,"sound":true}]}""");
        assertEquals(List.of(), errors(json));
        JsonNode models = ContentJson.read(ContentBuilder.build(Fixture.content(json), NOW).get(ContentBuilder.STORE)).get("models");
        assertEquals("optional", models.get(0).get("photo").asText());
        assertEquals("""
                {"id":"wizard-9","name":"Wizard 9","line":"Brand new","badge":"New","kind":"video","photo":"none","maxWords":300,\
                "shapes":[{"id":"round","label":"Round"}],"tiers":[{"id":"long","label":"Long","credits":260,"seconds":12,"sound":true}]}""", models.get(2).toString());
    }

    /** Every single value of the fixture, replaced by nothing, an empty text, a number, a list and an object. */
    @Test
    void noHalfWrittenDraftCrashesTheCheckOrTheFiles () {
        List<String> paths = new ArrayList<>();
        collect(Fixture.withAll(), "", paths);
        assertTrue(paths.size() > 200, "only " + paths.size());
        int published = 0;
        for (String path : paths) {
            for (String value : List.of("null", "\"\"", "-7", "[]", "[null]", "{}")) {
                Content content;
                try {
                    content = Fixture.content(replace(Fixture.withAll(), path, value));
                } catch (Error | NullPointerException refusedWhenSaving) {
                    continue;
                }
                try {
                    if (ContentCheck.run(content, false, NOW).problems().isFine()) {
                        ContentBuilder.build(content, NOW);
                        published++;
                    }
                } catch (RuntimeException e) {
                    throw new AssertionError(path + " = " + value, e);
                }
            }
        }
        assertTrue(published > 0);
    }

    private static ObjectNode replace (ObjectNode json, String path, String value) {
        int cut = path.lastIndexOf('/');
        JsonNode node = ContentJson.read(value);
        if (json.at(path.substring(0, cut)) instanceof ArrayNode list) {
            list.set(Integer.parseInt(path.substring(cut + 1)), node);
        } else {
            ((ObjectNode) json.at(path.substring(0, cut))).set(path.substring(cut + 1), node);
        }
        return json;
    }

    private static void collect (JsonNode node, String path, List<String> paths) {
        if (!path.isEmpty() && path.indexOf('/', 1) > 0) {
            paths.add(path);
        }
        node.fields().forEachRemaining(field -> collect(field.getValue(), path + "/" + field.getKey(), paths));
        for (int i = 0; node.isArray() && i < node.size(); i++) {
            collect(node.get(i), path + "/" + i, paths);
        }
    }

    @Test
    void anUnfinishedModelStopsNothing () {
        assertEquals(List.of(), errors(Fixture.with(Fixture.json(), "/models/-", "{\"id\":\"new-one\",\"name\":\"Soon\"}")));
    }

    @Test
    void aNewPackNeedsNoOtherRecord () {
        ObjectNode json = Fixture.with(Fixture.json(), "/store/packs/0/productId", "\"p9\"");
        assertEquals(List.of(), errors(json));
        List<String> live = ContentCheck.run(Fixture.content(json), true, NOW).problems().getErrors();
        assertTrue(live.stream().noneMatch(error -> error.startsWith("Pack p9")), live::toString);
    }

    /** "Small" is cheap, but the other choice moves the same step to the dear tier. */
    /** On the test channel nobody should have to wait for the pages. */
    @Test
    void aMissingLinkStopsOnlyTheLiveApp () {
        for (String path : List.of("/store/links/terms", "/store/links/privacy", "/store/links/help", "/store/links/rules", "/store/links/companies")) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            Content content = Fixture.content(Fixture.with(Fixture.json(), path, "null"));
            String expected = "Links: the address of the page " + name + " is missing";
            assertTrue(ContentCheck.run(content, true, NOW).problems().getErrors().contains(expected), name);
            assertTrue(ContentCheck.run(content, false, NOW).problems().isFine());
            assertTrue(ContentCheck.run(content, false, NOW).problems().getWarnings().contains(expected), name);
        }
        Content none = Fixture.content(Fixture.with(Fixture.json(), "/store/links", "null"));
        assertEquals(5, ContentCheck.run(none, true, NOW).problems().getErrors().stream().filter(error -> error.startsWith("Links: ")).count());
    }

    @Test
    void linksAndAdsAreInTheFileForPhones () {
        JsonNode store = ContentJson.read(ContentBuilder.build(Fixture.content(Fixture.json()), NOW).get("store"));
        assertEquals("{\"terms\":\"https://example.com/terms\",\"privacy\":\"https://example.com/privacy\",\"help\":\"https://example.com/help\","
                + "\"rules\":\"https://example.com/rules\",\"companies\":\"https://example.com/companies\"}", store.get("links").toString());
        assertEquals("{\"home\":true,\"afterResult\":false}", store.get("ads").toString());
        ObjectNode without = Fixture.with(Fixture.with(Fixture.json(), "/store/links", "null"), "/store/ads", "null");
        store = ContentJson.read(ContentBuilder.build(Fixture.content(without), NOW).get("store"));
        assertFalse(store.has("links") || store.has("ads"));
    }

    /** Before the first release there is none. */
    @Test
    void thePageInTheAppStoreMayBeMissing () {
        for (String value : List.of("null", "\"\"")) {
            Content none = Fixture.content(Fixture.with(Fixture.json(), "/store/links/app", value));
            assertTrue(ContentCheck.run(none, true, NOW).problems().getErrors().stream().noneMatch(error -> error.startsWith("Links: ")));
            assertTrue(ContentCheck.run(none, true, NOW).problems().getWarnings().stream().noneMatch(warning -> warning.startsWith("Links: ")));
            assertFalse(ContentJson.read(ContentBuilder.build(none, NOW).get("store")).get("links").has("app"));
        }
        Content content = Fixture.content(Fixture.with(Fixture.json(), "/store/links/app", "\"https://apps.apple.com/app/id1\""));
        assertTrue(ContentCheck.run(content, true, NOW).problems().getErrors().stream().noneMatch(error -> error.startsWith("Links: ")));
        assertEquals("https://apps.apple.com/app/id1", ContentJson.read(ContentBuilder.build(content, NOW).get("store")).at("/links/app").asText());
    }

    @Test
    void twoChoicesTogetherCannotGoBelowTheMargin () {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/3/form/-",
                "{\"type\":\"choice\",\"key\":\"look\",\"label\":\"Look\",\"options\":[{\"id\":\"plain\",\"label\":\"Plain\"},{\"id\":\"rich\",\"label\":\"Rich\"}]}");
        Fixture.with(json, "/effects/3/recipe/variants/-", "{\"key\":\"look\",\"option\":\"rich\",\"step\":1,\"tier\":\"big\"}");
        assertRefused(json, "small: only");
    }

    @Test
    void theBackupIsMeasuredAtTheLowestPrice () {
        ObjectNode json = Fixture.with(Fixture.json(), "/effects/3/recipe/backup",
                "[{\"model\":\"mover\",\"tier\":\"big\",\"prompt\":\"x\",\"images\":[\"photo\"]}]");
        List<String> warnings = ContentCheck.run(Fixture.content(json), false, NOW).problems().getWarnings();
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("at 140 credits when the backup is used")), warnings::toString);
    }

    @Test
    void typingMistakesAreNotIgnored () {
        assertThrows(Error.class, () -> Fixture.content(Fixture.with(Fixture.json(), "/effects/0/credit", "45")));
    }

    /** The same figures as in the price plan. */
    @ParameterizedTest
    @CsvSource({"145000,true,140,62", "230000,true,200,60", "280000,true,240,60", "300000,true,260,61", "42000,false,40,64", "50000,false,45,62", "1230000,true,980,60"})
    void marginAtTheCheapestPack (long cost, boolean video, int credits, int percent) {
        assertEquals(percent, Margin.percent(cost, video, credits, Fixture.content(Fixture.json()).store().getPacks()));
    }

    private static ObjectNode party () {
        return Fixture.with(Fixture.json(), "/campaigns/0/ready", "true");
    }

    private static void assertRefused (ObjectNode json, String expected) {
        List<String> errors = errors(json);
        assertTrue(errors.stream().anyMatch(error -> error.contains(expected)), errors::toString);
    }

    private static List<String> warnings (ObjectNode json) {
        return ContentCheck.run(Fixture.content(json), false, NOW).problems().getWarnings();
    }

    private static List<String> errors (ObjectNode json) {
        return ContentCheck.run(Fixture.content(json), false, NOW).problems().getErrors();
    }
}
