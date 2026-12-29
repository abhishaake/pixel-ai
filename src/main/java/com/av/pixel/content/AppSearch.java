package com.av.pixel.content;

import com.av.pixel.content.draft.Effect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

/**
 * Finds the same effects as the search in the app, lib/v8/content/search.dart, line by line. A change there has to be
 * made here and in phone.js too. All of them are tested with search-cases.json.
 */
public final class AppSearch {

    private static final Pattern BETWEEN_WORDS = Pattern.compile("[^a-z0-9\\u00c0-\\x{10ffff}]+");
    private static final Map<String, String> SPELLINGS = Map.ofEntries(
            Map.entry("color", "colour"), Map.entry("colorize", "colour"), Map.entry("colorise", "colour"), Map.entry("colored", "colour"),
            Map.entry("gray", "grey"), Map.entry("photograph", "photo"), Map.entry("photos", "photo"), Map.entry("pics", "picture"),
            Map.entry("pictures", "picture"), Map.entry("videos", "video"));
    private static final int SHORTEST_WITH_MISTAKE = 4;

    private AppSearch () {
    }

    /** @return the best first, otherwise in the order in which they came */
    public static List<Effect> find (Collection<Effect> effects, String text) {
        List<String> asked = words(text);
        if (asked.isEmpty()) {
            return List.of();
        }
        List<Effect> whole = new ArrayList<>(), starts = new ArrayList<>(), close = new ArrayList<>();
        for (Effect effect : effects) {
            Set<String> words = new LinkedHashSet<>(words(effect.getTitle()));
            words.addAll(words(effect.getGroup()));
            words.addAll(words(effect.getLine()));
            if (effect.getSearch() != null) {
                effect.getSearch().forEach(word -> words.addAll(words(word)));
            }
            words.add("video".equals(effect.getKind()) ? "video" : "picture");
            if (words.containsAll(asked)) {
                whole.add(effect);
            } else if (fits(asked, words, (word, other) -> other.startsWith(word))) {
                starts.add(effect);
            } else if (fits(asked, words, (word, other) -> other.startsWith(word) || isClose(word, other))) {
                close.add(effect);
            }
        }
        if (whole.isEmpty() && starts.isEmpty()) {
            return sorted(close, asked);
        }
        List<Effect> found = new ArrayList<>(sorted(whole, asked));
        found.addAll(sorted(starts, asked));
        return found;
    }

    private static boolean fits (List<String> asked, Set<String> words, BiPredicate<String, String> fit) {
        return asked.stream().allMatch(word -> words.stream().anyMatch(other -> fit.test(word, other)));
    }

    private static List<String> words (String text) {
        if (text == null) {
            return List.of();
        }
        return Arrays.stream(BETWEEN_WORDS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").trim().split(" "))
                .filter(word -> !word.isEmpty()).map(word -> SPELLINGS.getOrDefault(word, word)).toList();
    }

    private static List<Effect> sorted (List<Effect> effects, List<String> asked) {
        List<Effect> sorted = new ArrayList<>(effects.stream().filter(effect -> isInTitle(effect, asked)).toList());
        effects.stream().filter(effect -> !isInTitle(effect, asked)).forEach(sorted::add);
        return sorted;
    }

    private static boolean isInTitle (Effect effect, List<String> asked) {
        List<String> title = words(effect.getTitle());
        return asked.stream().anyMatch(word -> title.stream().anyMatch(other -> other.startsWith(word)));
    }

    /** One wrong, missing, extra or swapped letter in a word of at least four. */
    private static boolean isClose (String a, String b) {
        if (a.length() < SHORTEST_WITH_MISTAKE || Math.abs(a.length() - b.length()) > 1) {
            return false;
        }
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        return rest(a, i + 1).equals(rest(b, i + 1)) || rest(a, i).equals(rest(b, i + 1)) || rest(a, i + 1).equals(rest(b, i))
                || i + 1 < a.length() && i + 1 < b.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
                && rest(a, i + 2).equals(rest(b, i + 2));
    }

    private static String rest (String text, int from) {
        return from >= text.length() ? "" : text.substring(from);
    }
}
