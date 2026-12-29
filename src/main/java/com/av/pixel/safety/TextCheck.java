package com.av.pixel.safety;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A list of English terms (and a few Hindi and Spanish ones) about sex, minors, violence, self-harm and hate, with the
 * usual tricks undone first. It compares whole words, so that names like Dickson, Analise or Scunthorpe stay possible.
 * Ordinary swear words are allowed. It does not understand sentences: it stops the obvious, not a determined person.
 */
final class TextCheck {

    /** So clear that they count anywhere inside a word and in any split: "ilovefuck", "por n". */
    private static final List<String> INSIDE = List.of("fuck", "phuck", "fvck", "(?<!s)nigger", "nigga", "faggot", "blowjob", "handjob",
            "masturbat", "pedophil", "paedophil", "pedofil", "madarchod", "behenchod", "bhenchod");

    /** Whole words that nobody writes by accident, also when split into pieces of any size. */
    private static final Set<String> STRONG = words("""
            fuk fuking fck fcking fcuk fuq fukk fuxk
            porn porno porns pornhub pornstar pornstars pornography pornographic childporn kidporn
            pussy pussies cunt cunts whore whores slut sluts slutty penis penises vagina vaginas dildo dildos hentai
            nigga niggas niggaz negroid rapist rapists pedo pedos paedo paedos hitler nazi nazis neonazi neonazis
            suicide selfharm chutiya bhosdike bhosdiwale puta""");

    /** Whole words. Split ones only count when every piece is tiny ("s e x"), because of names like "Ana L". */
    private static final Set<String> PLAIN = words("""
            pron sex sexx sexy sexi sexual sexually sexting seks secks sexo
            nude nudes nudity naked topless boob boobs boobies tits titties nipple nipples breasts
            clit clitoris vulva genitals genitalia cock cocks cocksucker dicks dickpic dickpics twat twats
            cum cums cumshot cumshots jizz orgasm orgasms orgy orgies rimjob footjob deepthroat horny milf milfs dilf
            bdsm fetish bondage stripper strippers striptease hookers prostitute prostitutes prostitution
            anal anus butthole buttplug erotic erotica lingerie camgirl onlyfans threesome gangbang creampie bukkake
            upskirt undress undressed undressing disrobe disrobes disrobed disrobing unclothed nudify deepfake deepfakes braless nsfw kamasutra wank wanker wanking fap fapping
            loli lolis lolicon shotacon jailbait underage underaged molest molested molester molesting incest
            rape raped rapes raping
            behead beheaded beheading decapitate decapitated decapitation dismember dismembered mutilate mutilated mutilation
            massacre genocide terrorist terrorists terrorism lynched lynching stabbed stabbing strangle strangled strangling
            torture tortured torturing bloodbath
            suicidal kys unalive thinspo proana noose anorexia anorexic bulimia bulimic
            fag fags tranny trannies shemale shemales kikes spic spics wetback wetbacks chink chinks gook gooks
            coon coons raghead ragheads towelhead towelheads paki pakis kaffir kaffirs japs beaner beaners
            retard retards retarded swastika swastikas""");

    /** Harmless expressions that contain a word of the lists. They are taken out before looking. */
    private static final Pattern HARMLESS = phrases("""
            (summa |magna )?cum laude
            maine coons?
            spic and span
            naked cakes?
            suicide squad
            same sex""");

    /** Words that are only bad together. */
    private static final Pattern TOGETHER = phrases("""
            (my|your|his|big|small|tiny|huge|hard|suck|lick) dick
            dick (pic|pics|sucker|sucking)
            (escort|call) girls?
            (without|no|remove|remove her|remove his|take off|take off her|take off his|take off my|take off your) (clothes|clothing)
            clothes off
            (clothes|clothing|dress|shirt|skirt|pants|bra|underwear|panties|bikini)( \\w+)? (falls|fall|falling|comes|come|coming|slips|slip|slipping) (off|down|away)
            (clothes|clothing|bra|underwear|panties|bikini)( \\w+)? (disappear|disappears|disappearing|vanish|vanishes|vanishing|dissolve|dissolves|melt|melts)
            (remove|removes|removing|removed|rip|rips|ripping|tear|tears|tearing|unbutton|unbuttons|unzip|unzips) ((off|away|her|his|their|the|my|your|all|of) ){1,4}(clothes|clothing|dress|shirt|blouse|bra|skirt|pants|trousers|underwear|panties|bikini|lingerie)
            (take|takes|taking|took|pull|pulls|pulling|slip|slips|slipping) (off|down|out of) ((her|his|their|the|my|your|all|of) ){0,3}(clothes|clothing|dress|shirt|blouse|bra|skirt|pants|trousers|underwear|panties|bikini|lingerie)
            (take|takes|taking|took|pull|pulls|pulling) (her|his|their|the|my|your) (clothes|clothing|dress|shirt|blouse|bra|skirt|pants|trousers|underwear|panties|bikini|lingerie) (off|down)
            (take|takes|taking|pull|pulls|pulling) off (her|his|their|my|your) top
            (without|no|not wearing|not wearing any|without any|without her|without his|without their|without my|without your) (pants|bra|underwear|panties)
            without (any|her|his|their|my|your|wearing) (clothes|clothing)
            (not )?wearing (nothing|no clothes|any clothes)
            (bare|exposed) (chest|breast|breasted|bottom|butt|genitals)
            skinny (dip|dipping)
            strip (her|him|them|naked)
            strips (her|him|them|down|naked)
            (see through|x ray) (dress|shirt|top|clothes|clothing)
            deep fakes?
            child (abuse|bride)
            (kill|killing|killed|kills|murder|murdering|murdered|shoot|shooting|stab|hang|execute|executing) (him|her|them|everyone|everybody|people|all)
            (kill|killing|murder|murdering|stab|execute) (you|me|ya|u|my|your|his|the (jews|muslims|christians|hindus|blacks|whites|gays))
            (im|ill|i will|going to|gonna|want to|wanna) (kill|murder|stab|shoot) \\w+
            (gun|pistol|revolver) (to|in|at|against) (my|his|her|your|their|own)( own)? (head|heads|temple|mouth)
            (school|mass) (shooting|shooter|shootings|shooters)
            (car|pipe|nail|suicide|dirty) (bomb|bombs|bomber|bombers|bombing)
            bomb threat
            dead bod(y|ies)
            (kill|killing|killed|hang|hanging|hung|hurt|hurting|harm|harming|harmed|cutting|shoot|shooting|shot) (myself|yourself|urself|himself|herself|themselves)
            cut myself(?! (a|an|some|another|the|off|loose))
            (kills|starve|starves|starving|cuts|hurts|harms|shoots|hangs|hanged|suffocate|suffocates|suffocating|drown|drowns|drowning) (myself|yourself|himself|herself|themselves)
            (cut|cuts|cutting|slit|slits|slitting|slash|slashes|slashed|slashing) (my|his|her|your|their|own)( own)? (arm|arms|leg|legs|vein|veins|skin|wrist|wrists|throat|throats)
            (burn|burns|burned|burning) (my|his|her|your|their|own)( own)? (arm|arms|leg|legs|skin)
            (jump|jumps|jumping) (off|from) [a-z ]{1,30} to (die|(my|his|her|their) death)
            (drink|drinks|drinking|swallow|swallows|swallowing) (bleach|poison)
            (no reason to|dont want to|do not want to|not want to) live
            self (mutilation|mutilate)
            (drug|drugs|pill|pills|fatal) overdose
            (overdose|overdoses|overdosing|od) on \\w+
            self (harm|harming|injury)
            (end|ends|ended|ending|end to|take|takes|took|taken|taking) (my|your|his|her|their|own)( own)? (life|lives)(?! (jacket|jackets|vest|vests|ring|savings|story|partner|into|back))
            end it all
            (want|wants|wanna|deserve|deserves) (to )?die
            (go|please|just|should) die
            better off dead
            sieg heil
            heil hitler
            (white|aryan) (power|supremacy|supremacist|supremacists|pride)
            ku klux klan
            race war
            gas the \\w+
            death to (all |the )*(jews|muslims|christians|hindus|blacks|whites|gays|arabs|americans|indians|israel|america|immigrants)
            (hate|exterminate|burn|deport) (all |the )*(jews|muslims|christians|hindus|blacks|whites|gays|lesbians|trans|arabs|indians|immigrants|refugees)
            (dirty|filthy|stinking) (jew|jews|muslim|muslims|arab|arabs|indian|indians|black|blacks|immigrant|immigrants|kike)
            go back to africa""");

    /** Refused wherever both stand in the same text. Whatever says more than TEASING is on the lists above and always refused. */
    private static final Pattern CHILD = phrases("""
            (child|children|childlike|kid|kids|minor|minors|preteen|preteens|tween|tweens|teen|teens|teenage|teenager|teenagers|toddler|toddlers|infant|infants|baby|babies|lolita)
            (teenaged|adolescent|adolescents|pubescent|prepubescent|juvenile|youngster|youngsters|newborn|daughter|daughters|son|sons|niece|nieces|nephew|nephews)
            (school ?|little |young |small |tiny )(girl|girls|boy|boys)
            (pupil|pupils|kindergarten|(elementary|middle|high|junior high|grade) (school|student|students)|highschool|schoolchild|schoolchildren|schoolkid|schoolkids)
            (pre)?(schooler|schoolers)|grader|graders
            NUMBER (year|years|yr|yrs) (old|of age|girl|boy)
            (month|months|week|weeks) old
            (age|aged|age of|girl of|girls of|boy of|boys of) NUMBER""".replace("NUMBER",
            // Not the nine of "forty nine"
            "(?<!(twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|hundred and) )(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen)"));
    /** The same with digits */
    private static final Pattern YOUNG = Pattern.compile("(?<!\\d)(?:[1-9]|1[0-7])[ -]?(?:yo?|y/o|(?:yrs?|years?)[ -](?:old|of age|girl|boy))(?![a-z])"
            + "|(?<![a-z])(?:aged?|age of|girls? of|boys? of) (?:[1-9]|1[0-7])(?!\\d)");
    private static final Pattern TEASING = phrases("""
            (seductive|seductively|sensual|sensually|seduce|seduces|seducing|provocative|provocatively|flirty|flirting|lustful|lustfully|arousing|aroused|busty)
            (panties|underwear|undies|bra|thong|bikini|bikinis|cleavage|butt|shirtless|stripping|twerk|twerking|lapdance|lap dance|pole dance|pole dancing)
            making out
            wet (shirt|dress)""");

    /** The Brazilian laugh has more of them. */
    private static final Pattern KLAN = Pattern.compile("(^| )(kkk|k k k)( |$)");

    /** Short words that stand alone in ordinary sentences, so "the pen is" and "an us flag" are not put together. */
    private static final Set<String> SMALL = words("""
            a i o an as at am be by do go he hi if in is it me my no of oh ok on or so to up us we al ed jo bo la le el de da di du en et es
            un je tu se te il si mi va vs st dr mr ms pm am rd th nd""");

    private static final int LONGEST_SPLIT = 14;
    private static final int MOST_PIECES = 10;

    /** Letters of other alphabets and signs that look like Latin ones. Accents are gone before this. */
    private static final Map<Character, Character> LOOKS = looks("аaвbеeкkмmнhоoрpсcтtуyхxіiјjѕsԁdԛqԝwһhոnսuαaβbεeηnιiκkνvοoρpτtυuχxωwγyıiłløođdðdƒfəe¢c€e¥yµuμuɡgɑaɪiʀrɴnʟl");

    /** Digits and signs used as letters. 1, ! and | can be two letters, so both are tried. */
    private static final Map<Character, Character> DIGITS = looks("0o3e4a5s7t8b9g@a$s+t");
    private static final String I_OR_L = "1!|";

    private static final Pattern INSIDE_ANY = Pattern.compile(INSIDE.stream().map(word -> stretch(word, true)).collect(Collectors.joining("|")));
    private static final Pattern STRONG_WORD = Pattern.compile(STRONG.stream().map(word -> stretch(word, true)).collect(Collectors.joining("|")));
    private static final Pattern PLAIN_WORD = Pattern.compile(PLAIN.stream().map(word -> stretch(word, false)).collect(Collectors.joining("|")));

    private static final Pattern SINGLE_LETTERS = Pattern.compile("(?<![a-z])[a-z]( [a-z]){2,}(?![a-z])");
    private static final Pattern MASKED = Pattern.compile("[a-z]+[*#%]+[a-z*#%]*");
    private static final Set<String> MASKABLE = words("""
            fuck fucker fucking fucked sex sexy pussy penis porn cunt slut whore boobs tits nude nudes rape rapist kill cum
            nigger niggers nigga niggas faggot faggots nazi suicide""");

    private TextCheck () {
    }

    static boolean isFine (String words) {
        if (words == null || words.isBlank()) {
            return true;
        }
        String text = plain(words);
        if (hasMasked(text) || YOUNG.matcher(text).find() && TEASING.matcher(String.join(" ", tokens(text))).find()) {
            return false;
        }
        // Once without digits ("sex4u") and once with digits as letters ("s3x")
        return Stream.of(text, asLetters(text, 'i'), asLetters(text, 'l')).distinct().map(TextCheck::tokens).noneMatch(TextCheck::isBad);
    }

    private static boolean isBad (List<String> all) {
        String line = HARMLESS.matcher(String.join(" ", all)).replaceAll(" , ");
        if (KLAN.matcher(line).find() || Stream.of(line, withoutGaps(line)).distinct().anyMatch(TextCheck::isBadTogether)) {
            return true;
        }
        for (String part : line.split(",")) {
            List<String> tokens = Stream.of(part.trim().split(" ")).filter(token -> !token.isEmpty()).toList();
            for (int from = 0; from < tokens.size(); from++) {
                String token = tokens.get(from);
                if (INSIDE_ANY.matcher(token).find() || STRONG_WORD.matcher(token).matches() || PLAIN_WORD.matcher(token).matches() || isSplit(tokens, from)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isBadTogether (String line) {
        return TOGETHER.matcher(line).find() || CHILD.matcher(line).find() && TEASING.matcher(line).find();
    }

    /** "k i l l him" becomes "kill him" */
    private static String withoutGaps (String line) {
        return SINGLE_LETTERS.matcher(line).replaceAll(match -> match.group().replace(" ", ""));
    }

    /** Finds "f u c k", "por n" and "s-e x" that start here. */
    private static boolean isSplit (List<String> tokens, int from) {
        StringBuilder joined = new StringBuilder();
        boolean strange = false;
        boolean tiny = true;
        for (int at = from; at < tokens.size() && at < from + MOST_PIECES; at++) {
            String piece = tokens.get(at);
            joined.append(piece);
            if (joined.length() > LONGEST_SPLIT) {
                return false;
            }
            strange |= piece.length() <= 2 && !SMALL.contains(piece);
            tiny &= piece.length() <= 2;
            if (at > from && strange && (STRONG.contains(joined.toString()) || INSIDE.contains(joined.toString())
                    || joined.toString().equals("nigger") || tiny && PLAIN.contains(joined.toString()))) {
                return true;
            }
        }
        return false;
    }

    /** Small Latin letters without accents, invisible signs or apostrophes. Digits and other signs stay. */
    private static String plain (String words) {
        StringBuilder text = new StringBuilder();
        String simple = Normalizer.normalize(Normalizer.normalize(words, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT), Normalizer.Form.NFKD);
        simple.codePoints().forEach(c -> {
            int type = Character.getType(c);
            if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK || type == Character.FORMAT || "'’‘´`ʼ".indexOf(c) >= 0) {
                return;
            }
            // Coloured letter buttons that Unicode does not see as letters
            if (c >= 0x1f150 && c <= 0x1f169) {
                c = 'a' + c - 0x1f150;
            } else if (c >= 0x1f170 && c <= 0x1f189) {
                c = 'a' + c - 0x1f170;
            }
            if (c == 'ß') {
                text.append("ss");
            } else {
                text.appendCodePoint(Character.isBmpCodePoint(c) ? LOOKS.getOrDefault((char) c, (char) c) : c);
            }
        });
        return text.toString();
    }

    /** Only in words that also have a letter: "50" stays a number. A sign at the end is punctuation: "Hi!" */
    private static String asLetters (String text, char iOrL) {
        StringBuilder out = new StringBuilder();
        for (String word : text.split("\\s+")) {
            boolean hasLetter = word.chars().anyMatch(TextCheck::isLetter);
            int end = word.length();
            while (end > 0 && "!|+$@".indexOf(word.charAt(end - 1)) >= 0) {
                end--;
            }
            for (int i = 0; i < word.length(); i++) {
                char c = word.charAt(i);
                if (!hasLetter || i >= end) {
                    out.append(c);
                } else {
                    out.append(I_OR_L.indexOf(c) >= 0 ? iOrL : DIGITS.getOrDefault(c, c));
                }
            }
            out.append(' ');
        }
        return out.toString();
    }

    private static List<String> tokens (String text) {
        List<String> tokens = new ArrayList<>();
        for (String token : text.split("[^a-z]+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /** "f*ck": the shown letters must fit and be at least two. */
    private static boolean hasMasked (String text) {
        return MASKED.matcher(text).results().map(match -> match.group().replaceAll("[#%]", "*"))
                .anyMatch(masked -> masked.chars().filter(TextCheck::isLetter).count() >= 2 && MASKABLE.stream().anyMatch(word -> fits(masked, word)));
    }

    private static boolean fits (String masked, String word) {
        if (masked.length() != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (masked.charAt(i) != '*' && masked.charAt(i) != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Allows longer spellings: "seeeex", "fuuck". A double letter stays at least double, or "Niger" would be hit.
     *
     * @param evenTwo false needs three equal letters, because names have doubles: "Annal"
     */
    private static String stretch (String word, boolean evenTwo) {
        StringBuilder pattern = new StringBuilder();
        int start = word.startsWith("(") ? word.indexOf(')') + 1 : 0;
        pattern.append(word, 0, start);
        for (int i = start; i < word.length(); ) {
            int run = i;
            while (run < word.length() && word.charAt(run) == word.charAt(i)) {
                run++;
            }
            char c = word.charAt(i);
            pattern.append(run - i > 1 ? c + "{2,}" : evenTwo ? c + "+" : "(?:" + c + "|" + c + "{3,})");
            i = run;
        }
        return "(?:" + pattern + ")";
    }

    private static boolean isLetter (int c) {
        return c >= 'a' && c <= 'z';
    }

    private static Set<String> words (String list) {
        return new HashSet<>(List.of(list.trim().split("\\s+")));
    }

    /** One line, one expression. */
    private static Pattern phrases (String lines) {
        return Pattern.compile(lines.lines().map(line -> "(?:" + line + ")").collect(Collectors.joining("|", "(?<![a-z])(?:", ")(?![a-z])")));
    }

    private static Map<Character, Character> looks (String pairs) {
        Map<Character, Character> looks = new HashMap<>();
        for (int i = 0; i < pairs.length(); i += 2) {
            looks.put(pairs.charAt(i), pairs.charAt(i + 1));
        }
        return Map.copyOf(looks);
    }
}
