package com.murong.stcraft.tavern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.network.ChatLine;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Загрузка и активация записей World Info / Lorebook по правилам SillyTavern:
 * глобальные книги, книги персонажа (основная, дополнительные и встроенная character_book) и книга персоны.
 */
public final class Lorebook
{
    private Lorebook() {}

    // Позиции вставки (world_info_position в SillyTavern)
    public static final int POS_BEFORE = 0;
    public static final int POS_AFTER = 1;
    public static final int POS_AN_TOP = 2;
    public static final int POS_AN_BOTTOM = 3;
    public static final int POS_AT_DEPTH = 4;
    public static final int POS_EM_TOP = 5;
    public static final int POS_EM_BOTTOM = 6;
    public static final int POS_OUTLET = 7;

    // Логика вторичных ключей (world_info_logic)
    private static final int LOGIC_AND_ANY = 0;
    private static final int LOGIC_NOT_ALL = 1;
    private static final int LOGIC_NOT_ANY = 2;
    private static final int LOGIC_AND_ALL = 3;

    // Стратегия объединения книг персонажа и глобальных (world_info_insertion_strategy)
    private static final int STRATEGY_EVENLY = 0;
    private static final int STRATEGY_CHARACTER_FIRST = 1;
    private static final int STRATEGY_GLOBAL_FIRST = 2;

    private static final Pattern REGEX_KEY = Pattern.compile("^/(.+)/([gimsuydv]*)$", Pattern.DOTALL);

    public record DepthInjection(int depth, String role, int order, String content) {}

    public record Result(
            String before,
            String after,
            List<String> emTop,
            List<String> emBottom,
            List<DepthInjection> depthInjections
    ) {
        public static final Result EMPTY = new Result("", "", List.of(), List.of(), List.of());
    }

    public record BookPlan(
            String personaBook,
            List<String> characterBooks,
            List<String> globalBooks,
            List<String> allBooksToFetch
    ) {}

    public record Entry(
            String world,
            int uid,
            List<String> keys,
            List<String> secondaryKeys,
            String content,
            boolean constant,
            boolean selective,
            int selectiveLogic,
            int order,
            int position,
            int depth,
            int role,
            boolean disable,
            boolean useProbability,
            int probability,
            boolean ignoreBudget,
            boolean excludeRecursion,
            boolean preventRecursion,
            int delayUntilRecursion,
            Integer scanDepth,
            Boolean caseSensitive,
            Boolean matchWholeWords,
            boolean matchPersonaDescription,
            boolean matchCharacterDescription,
            boolean matchCharacterPersonality,
            boolean matchCharacterDepthPrompt,
            boolean matchScenario,
            boolean matchCreatorNotes,
            boolean characterFilterExclude,
            List<String> characterFilterNames,
            boolean forceActivate,
            boolean dontActivate
    ) {}

    public static String charaFileName(String avatar)
    {
        if (avatar == null) return "";
        int dot = avatar.lastIndexOf('.');
        return dot > 0 ? avatar.substring(0, dot) : avatar;
    }

    /**
     * В актуальных версиях SillyTavern глобальные книги (world_info.globalSelect),
     * доп. книги персонажей (world_info.charLore) и все параметры world_info_*
     * лежат внутри объекта settings.world_info_settings (со старым корнем settings как fallback).
     */
    private static JsonObject wiSettings(TavernClient.Settings st)
    {
        JsonObject root = st.root();
        if (root.has("world_info_settings") && root.get("world_info_settings").isJsonObject()) {
            return root.getAsJsonObject("world_info_settings");
        }
        return root;
    }

    /** Определяет, какие книги нужно подгрузить из Таверны для данного персонажа, персоны и настроек. */
    public static BookPlan planBooks(TavernCharacter ch, TavernClient.Settings st, Persona pe)
    {
        JsonObject wis = wiSettings(st);
        List<String> global = new ArrayList<>();
        JsonElement wiEl = wis.has("world_info") ? wis.get("world_info") : st.root().get("world_info");
        if (wiEl != null) {
            if (wiEl.isJsonPrimitive() && !wiEl.getAsString().isBlank()) {
                global.add(wiEl.getAsString().trim());
            } else if (wiEl.isJsonArray()) {
                for (JsonElement e : wiEl.getAsJsonArray()) {
                    if (e.isJsonPrimitive() && !e.getAsString().isBlank()) global.add(e.getAsString().trim());
                }
            } else if (wiEl.isJsonObject()) {
                JsonElement gs = wiEl.getAsJsonObject().get("globalSelect");
                if (gs != null && gs.isJsonArray()) {
                    for (JsonElement e : gs.getAsJsonArray()) {
                        if (e.isJsonPrimitive() && !e.getAsString().isBlank()) global.add(e.getAsString().trim());
                    }
                }
            }
        }

        String personaBook = st.personaLorebook(pe.avatar());
        if (!personaBook.isBlank() && global.contains(personaBook)) {
            personaBook = ""; // уже включена глобально
        }

        LinkedHashSet<String> charSet = new LinkedHashSet<>();
        if (!ch.world().isBlank()) charSet.add(ch.world().trim());

        if (wiEl != null && wiEl.isJsonObject()) {
            JsonElement charLore = wiEl.getAsJsonObject().get("charLore");
            String fileName = charaFileName(ch.avatar());
            if (charLore != null && charLore.isJsonArray() && !fileName.isEmpty()) {
                for (JsonElement el : charLore.getAsJsonArray()) {
                    if (!el.isJsonObject()) continue;
                    JsonObject co = el.getAsJsonObject();
                    if (!fileName.equals(str(co, "name"))) continue;
                    JsonElement extra = co.get("extraBooks");
                    if (extra != null && extra.isJsonArray()) {
                        for (JsonElement b : extra.getAsJsonArray()) {
                            if (b.isJsonPrimitive() && !b.getAsString().isBlank()) charSet.add(b.getAsString().trim());
                        }
                    }
                }
            }
        }

        charSet.removeAll(global);
        if (!personaBook.isBlank()) charSet.remove(personaBook);

        LinkedHashSet<String> toFetch = new LinkedHashSet<>();
        if (!personaBook.isBlank()) toFetch.add(personaBook);
        toFetch.addAll(charSet);
        toFetch.addAll(global);

        return new BookPlan(personaBook, List.copyOf(charSet), List.copyOf(global), List.copyOf(toFetch));
    }

    /** Разбирает JSON файла книги из /api/worldinfo/get или встроенный data.character_book карточки V2. */
    public static List<Entry> parseBook(String worldName, JsonElement rootEl)
    {
        if (rootEl == null || !rootEl.isJsonObject()) return List.of();
        JsonElement entriesEl = rootEl.getAsJsonObject().get("entries");
        if (entriesEl == null) return List.of();

        List<Entry> list = new ArrayList<>();
        if (entriesEl.isJsonObject()) {
            int fallbackUid = 0;
            for (var kv : entriesEl.getAsJsonObject().entrySet()) {
                if (kv.getValue().isJsonObject()) {
                    Entry e = parseEntry(worldName, kv.getValue().getAsJsonObject(), fallbackUid++);
                    if (e != null) list.add(e);
                }
            }
        } else if (entriesEl.isJsonArray()) {
            int fallbackUid = 0;
            for (JsonElement el : entriesEl.getAsJsonArray()) {
                if (el.isJsonObject()) {
                    Entry e = parseEntry(worldName, el.getAsJsonObject(), fallbackUid++);
                    if (e != null) list.add(e);
                }
            }
        }
        return list;
    }

    private static Entry parseEntry(String worldName, JsonObject o, int fallbackUid)
    {
        JsonObject ext = o.has("extensions") && o.get("extensions").isJsonObject()
                ? o.getAsJsonObject("extensions") : new JsonObject();

        int uid = intOr(o, "uid", intOr(o, "id", fallbackUid));
        boolean disable = o.has("disable") ? boolOr(o, "disable", false)
                : (o.has("enabled") && !boolOr(o, "enabled", true));

        List<String> keys = strList(o, o.has("key") ? "key" : "keys");
        List<String> secondaryKeys = strList(o, o.has("keysecondary") ? "keysecondary" : "secondary_keys");

        String rawContent = str(o, "content");
        boolean forceActivate = false;
        boolean dontActivate = false;
        if (rawContent.startsWith("@@")) {
            String[] lines = rawContent.split("\n", -1);
            int idx = 0;
            while (idx < lines.length && lines[idx].startsWith("@@")) {
                String d = lines[idx].startsWith("@@@") ? lines[idx].substring(1).trim() : lines[idx].trim();
                if (d.startsWith("@@activate")) forceActivate = true;
                else if (d.startsWith("@@dont_activate")) dontActivate = true;
                idx++;
            }
            rawContent = String.join("\n", Arrays.copyOfRange(lines, idx, lines.length));
        }

        boolean constant = boolOr(o, "constant", false);
        boolean selective = o.has("selective") ? boolOr(o, "selective", true) : !secondaryKeys.isEmpty();
        int selectiveLogic = intOr(o, "selectiveLogic", intOr(ext, "selectiveLogic", LOGIC_AND_ANY));
        int order = intOr(o, "order", intOr(o, "insertion_order", 100));

        int position = POS_BEFORE;
        if (ext.has("position") && ext.get("position").isJsonPrimitive() && ext.get("position").getAsJsonPrimitive().isNumber()) {
            position = ext.get("position").getAsInt();
        } else if (o.has("position") && o.get("position").isJsonPrimitive()) {
            var prim = o.get("position").getAsJsonPrimitive();
            if (prim.isNumber()) position = prim.getAsInt();
            else if ("after_char".equalsIgnoreCase(prim.getAsString())) position = POS_AFTER;
        }

        int depth = intOr(o, "depth", intOr(ext, "depth", 4));
        int role = intOr(o, "role", intOr(ext, "role", 0));

        boolean useProbability = boolOr(o, "useProbability", boolOr(ext, "useProbability", false));
        int probability = intOr(o, "probability", intOr(ext, "probability", 100));
        boolean ignoreBudget = boolOr(o, "ignoreBudget", boolOr(ext, "ignore_budget", false));

        boolean excludeRecursion = boolOr(o, "excludeRecursion", boolOr(ext, "exclude_recursion", false));
        boolean preventRecursion = boolOr(o, "preventRecursion", boolOr(ext, "prevent_recursion", false));
        int delayUntilRecursion = delayLevel(o.has("delayUntilRecursion") ? o.get("delayUntilRecursion") : ext.get("delay_until_recursion"));

        Integer scanDepth = nullableInt(o, "scanDepth", nullableInt(ext, "scan_depth", null));
        Boolean caseSensitive = nullableBool(o, "caseSensitive", nullableBool(ext, "case_sensitive", null));
        Boolean matchWholeWords = nullableBool(o, "matchWholeWords", nullableBool(ext, "match_whole_words", null));

        boolean matchPersona = boolOr(o, "matchPersonaDescription", boolOr(ext, "match_persona_description", false));
        boolean matchDesc = boolOr(o, "matchCharacterDescription", boolOr(ext, "match_character_description", false));
        boolean matchPers = boolOr(o, "matchCharacterPersonality", boolOr(ext, "match_character_personality", false));
        boolean matchDepth = boolOr(o, "matchCharacterDepthPrompt", boolOr(ext, "match_character_depth_prompt", false));
        boolean matchScen = boolOr(o, "matchScenario", boolOr(ext, "match_scenario", false));
        boolean matchNotes = boolOr(o, "matchCreatorNotes", boolOr(ext, "match_creator_notes", false));

        boolean filterExclude = false;
        List<String> filterNames = List.of();
        if (o.has("characterFilter") && o.get("characterFilter").isJsonObject()) {
            JsonObject cf = o.getAsJsonObject("characterFilter");
            filterExclude = boolOr(cf, "isExclude", false);
            filterNames = strList(cf, "names");
        }

        return new Entry(
                worldName, uid, keys, secondaryKeys, rawContent, constant, selective, selectiveLogic,
                order, position, depth, role, disable, useProbability, probability, ignoreBudget,
                excludeRecursion, preventRecursion, delayUntilRecursion, scanDepth, caseSensitive, matchWholeWords,
                matchPersona, matchDesc, matchPers, matchDepth, matchScen, matchNotes,
                filterExclude, filterNames, forceActivate, dontActivate
        );
    }

    /** Вычисляет активные записи Lorebook для текущего диалога. */
    public static Result evaluate(
            TavernCharacter ch,
            TavernClient.Settings st,
            Persona pe,
            List<ChatLine> talk,
            BookPlan plan,
            Map<String, List<Entry>> fetchedBooks
    ) {
        Comparator<Entry> descOrder = (a, b) -> Integer.compare(b.order(), a.order());

        List<Entry> personaEntries = new ArrayList<>(fetchedBooks.getOrDefault(plan.personaBook(), List.of()));
        personaEntries.sort(descOrder);

        List<Entry> charEntries = new ArrayList<>();
        for (String b : plan.characterBooks()) {
            charEntries.addAll(fetchedBooks.getOrDefault(b, List.of()));
        }
        // Если основная внешняя книга персонажа не задана или пуста, подключаем встроенный в карточку character_book
        boolean primaryLoaded = !ch.world().isBlank() && !fetchedBooks.getOrDefault(ch.world().trim(), List.of()).isEmpty();
        if (!primaryLoaded && !ch.embeddedBook().isEmpty()) {
            charEntries.addAll(ch.embeddedBook());
        }

        List<Entry> globalEntries = new ArrayList<>();
        for (String b : plan.globalBooks()) {
            globalEntries.addAll(fetchedBooks.getOrDefault(b, List.of()));
        }

        JsonObject root = st.root();
        JsonObject wis = wiSettings(st);
        int strategy = intOr(wis, "world_info_character_strategy",
                intOr(root, "world_info_character_strategy", STRATEGY_CHARACTER_FIRST));

        List<Entry> sorted = new ArrayList<>(personaEntries);
        if (strategy == STRATEGY_CHARACTER_FIRST) {
            charEntries.sort(descOrder);
            globalEntries.sort(descOrder);
            sorted.addAll(charEntries);
            sorted.addAll(globalEntries);
        } else if (strategy == STRATEGY_GLOBAL_FIRST) {
            globalEntries.sort(descOrder);
            charEntries.sort(descOrder);
            sorted.addAll(globalEntries);
            sorted.addAll(charEntries);
        } else {
            List<Entry> combined = new ArrayList<>(globalEntries.size() + charEntries.size());
            combined.addAll(globalEntries);
            combined.addAll(charEntries);
            combined.sort(descOrder);
            sorted.addAll(combined);
        }

        if (sorted.isEmpty()) return Result.EMPTY;

        int defaultScanDepth = Math.max(0, intOr(wis, "world_info_depth", intOr(root, "world_info_depth", 4)));
        boolean includeNames = boolOr(wis, "world_info_include_names", boolOr(root, "world_info_include_names", true));
        boolean recursive = boolOr(wis, "world_info_recursive", boolOr(root, "world_info_recursive", false));
        int maxRecursionSteps = intOr(wis, "world_info_max_recursion_steps", intOr(root, "world_info_max_recursion_steps", 0));
        boolean globalCaseSensitive = boolOr(wis, "world_info_case_sensitive", boolOr(root, "world_info_case_sensitive", false));
        boolean globalWholeWords = boolOr(wis, "world_info_match_whole_words", boolOr(root, "world_info_match_whole_words", false));

        int maxContext = Math.max(8192, Math.max(intOr(root, "max_context", 8192), intOr(st.oai(), "openai_max_context", 8192)));
        int wiBudgetPct = Math.min(100, Math.max(1, intOr(wis, "world_info_budget", intOr(root, "world_info_budget", 25))));
        int wiBudgetCap = intOr(wis, "world_info_budget_cap", intOr(root, "world_info_budget_cap", 0));
        int tokenBudget = Math.max(1, Math.round(wiBudgetPct * maxContext / 100.0f));
        if (wiBudgetCap > 0 && tokenBudget > wiBudgetCap) tokenBudget = wiBudgetCap;

        String charName = ch.name();
        String userName = pe.name();
        String fileName = charaFileName(ch.avatar());

        // Сообщения диалога от новых к старым (depth 0 — последняя реплика)
        List<String> reversedChat = new ArrayList<>(talk.size());
        for (int i = talk.size() - 1; i >= 0; i--) {
            ChatLine l = talk.get(i);
            String speaker = l.role() == ChatLine.PLAYER ? userName : charName;
            reversedChat.add(includeNames ? (speaker + ": " + l.text().trim()) : l.text().trim());
        }

        String personaDesc = mac(pe.description(), charName, userName);
        String charDesc = mac(ch.description(), charName, userName);
        String charPers = mac(ch.personality(), charName, userName);
        String charDepth = mac(ch.depthPrompt(), charName, userName);
        String charScen = mac(ch.scenario(), charName, userName);
        String charNotes = mac(ch.creatorNotes(), charName, userName);

        Map<String, Entry> activated = new LinkedHashMap<>();
        Map<String, String> resolvedContent = new HashMap<>();
        Set<String> failedProbability = new HashSet<>();
        List<String> recurseBuffer = new ArrayList<>();

        int usedTokens = 0;
        boolean budgetOverflowed = false;
        int stepLimit = recursive ? (maxRecursionSteps > 0 ? Math.min(maxRecursionSteps, 10) : 6) : 1;

        for (int step = 0; step < stepLimit; step++) {
            boolean isRecursion = step > 0;
            List<Entry> newlyActivated = new ArrayList<>();

            for (Entry entry : sorted) {
                String keyId = entry.world() + "#" + entry.uid();
                if (activated.containsKey(keyId) || failedProbability.contains(keyId)) continue;
                if (entry.disable() || entry.dontActivate()) continue;

                if (!entry.characterFilterNames().isEmpty() && !fileName.isEmpty()) {
                    boolean included = entry.characterFilterNames().contains(fileName);
                    if (entry.characterFilterExclude() ? included : !included) continue;
                }

                if (!isRecursion && entry.delayUntilRecursion() > 0) continue;
                if (isRecursion && entry.delayUntilRecursion() > step) continue;
                if (isRecursion && recursive && entry.excludeRecursion()) continue;

                boolean match = false;
                if (entry.forceActivate() || entry.constant()) {
                    match = true;
                } else if (!entry.keys().isEmpty()) {
                    int depth = entry.scanDepth() != null ? Math.max(0, entry.scanDepth()) : defaultScanDepth;
                    String haystack = buildScanBuffer(entry, reversedChat, depth, recurseBuffer,
                            personaDesc, charDesc, charPers, charDepth, charScen, charNotes);
                    if (!haystack.isEmpty()) {
                        boolean cs = entry.caseSensitive() != null ? entry.caseSensitive() : globalCaseSensitive;
                        boolean ww = entry.matchWholeWords() != null ? entry.matchWholeWords() : globalWholeWords;
                        match = matchesEntry(entry, haystack, charName, userName, cs, ww);
                    }
                }

                if (!match) continue;
                if (budgetOverflowed && !entry.ignoreBudget()) continue;

                if (entry.useProbability() && entry.probability() < 100) {
                    if (entry.probability() <= 0 || ThreadLocalRandom.current().nextInt(100) >= entry.probability()) {
                        failedProbability.add(keyId);
                        continue;
                    }
                }

                String text = mac(entry.content(), charName, userName).trim();
                if (text.isEmpty()) continue;

                int approxTokens = Math.max(1, (text.length() + 3) / 4);
                if (!entry.ignoreBudget() && usedTokens + approxTokens > tokenBudget) {
                    budgetOverflowed = true;
                    continue;
                }

                if (!entry.ignoreBudget()) usedTokens += approxTokens;
                activated.put(keyId, entry);
                resolvedContent.put(keyId, text);
                if (!entry.preventRecursion()) newlyActivated.add(entry);
            }

            if (!recursive || budgetOverflowed || newlyActivated.isEmpty()) break;
            for (Entry e : newlyActivated) {
                String t = resolvedContent.get(e.world() + "#" + e.uid());
                if (t != null && !t.isEmpty()) recurseBuffer.add(t);
            }
        }

        STCraft.LOGGER.info("Lorebook for {}: books={}, activated={}/{}",
                charName, plan.allBooksToFetch(), activated.size(), sorted.size());
        if (activated.isEmpty()) return Result.EMPTY;

        // Порядок вставки в промпт: от меньшего order к большему (в ST sort(b-a) + unshift даёт возрастание order)
        List<Map.Entry<String, Entry>> ordered = new ArrayList<>(activated.entrySet());
        ordered.sort(Comparator.comparingInt(e -> e.getValue().order()));

        List<String> beforeList = new ArrayList<>();
        List<String> afterList = new ArrayList<>();
        List<String> emTop = new ArrayList<>();
        List<String> emBottom = new ArrayList<>();
        List<DepthInjection> depthInjections = new ArrayList<>();

        for (var kv : ordered) {
            Entry e = kv.getValue();
            String text = resolvedContent.get(kv.getKey());
            if (text == null || text.isEmpty()) continue;

            switch (e.position()) {
                case POS_BEFORE -> beforeList.add(text);
                case POS_AFTER -> afterList.add(text);
                case POS_EM_TOP -> emTop.add(text);
                case POS_EM_BOTTOM -> emBottom.add(text);
                case POS_AN_TOP -> depthInjections.add(
                        new DepthInjection(4, "system", -1000 + e.order(), text));
                case POS_AN_BOTTOM -> depthInjections.add(
                        new DepthInjection(4, "system", 1000 + e.order(), text));
                case POS_AT_DEPTH -> depthInjections.add(
                        new DepthInjection(Math.max(0, e.depth()), roleName(e.role()), e.order(), text));
                default -> { }
            }
        }

        String wiFormat = st.wiFormat();
        String before = formatWi(String.join("\n", beforeList), wiFormat, charName, userName);
        String after = formatWi(String.join("\n", afterList), wiFormat, charName, userName);

        return new Result(before, after, emTop, emBottom, depthInjections);
    }

    private static String formatWi(String content, String wiFormat, String charName, String userName)
    {
        if (content.isBlank()) return "";
        if (wiFormat == null || wiFormat.isBlank()) return content;
        String fmt = mac(wiFormat, charName, userName);
        return fmt.contains("{0}") ? fmt.replace("{0}", content) : content;
    }

    private static String roleName(int role)
    {
        return switch (role) {
            case 1 -> "user";
            case 2 -> "assistant";
            default -> "system";
        };
    }

    private static String buildScanBuffer(
            Entry entry,
            List<String> reversedChat,
            int depth,
            List<String> recurseBuffer,
            String personaDesc,
            String charDesc,
            String charPers,
            String charDepth,
            String charScen,
            String charNotes
    ) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(depth, reversedChat.size());
        for (int i = 0; i < limit; i++) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append(reversedChat.get(i));
        }
        appendIf(sb, entry.matchPersonaDescription(), personaDesc);
        appendIf(sb, entry.matchCharacterDescription(), charDesc);
        appendIf(sb, entry.matchCharacterPersonality(), charPers);
        appendIf(sb, entry.matchCharacterDepthPrompt(), charDepth);
        appendIf(sb, entry.matchScenario(), charScen);
        appendIf(sb, entry.matchCreatorNotes(), charNotes);
        for (String r : recurseBuffer) appendIf(sb, true, r);
        return sb.toString();
    }

    private static void appendIf(StringBuilder sb, boolean cond, String text)
    {
        if (cond && text != null && !text.isBlank()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append(text);
        }
    }

    private static boolean matchesEntry(
            Entry entry, String haystack, String charName, String userName,
            boolean caseSensitive, boolean wholeWords
    ) {
        boolean primary = false;
        for (String rawKey : entry.keys()) {
            String key = mac(rawKey, charName, userName).trim();
            if (!key.isEmpty() && matchKey(haystack, key, caseSensitive, wholeWords)) {
                primary = true;
                break;
            }
        }
        if (!primary) return false;
        if (!entry.selective() || entry.secondaryKeys().isEmpty()) return true;

        boolean hasAny = false;
        boolean hasAll = true;
        int checked = 0;
        for (String rawSec : entry.secondaryKeys()) {
            String sec = mac(rawSec, charName, userName).trim();
            if (sec.isEmpty()) continue;
            checked++;
            boolean m = matchKey(haystack, sec, caseSensitive, wholeWords);
            if (m) hasAny = true;
            else hasAll = false;

            if (entry.selectiveLogic() == LOGIC_AND_ANY && m) return true;
            if (entry.selectiveLogic() == LOGIC_NOT_ALL && !m) return true;
        }
        if (checked == 0) return true;
        if (entry.selectiveLogic() == LOGIC_NOT_ANY) return !hasAny;
        if (entry.selectiveLogic() == LOGIC_AND_ALL) return hasAll;
        return false;
    }

    private static boolean matchKey(String haystack, String needle, boolean caseSensitive, boolean wholeWords)
    {
        Matcher rm = REGEX_KEY.matcher(needle);
        if (rm.matches()) {
            String pattern = rm.group(1);
            String flags = rm.group(2);
            int jFlags = Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
            if (flags.indexOf('i') >= 0) jFlags |= Pattern.CASE_INSENSITIVE;
            if (flags.indexOf('m') >= 0) jFlags |= Pattern.MULTILINE;
            if (flags.indexOf('s') >= 0) jFlags |= Pattern.DOTALL;
            try {
                return Pattern.compile(pattern, jFlags).matcher(haystack).find();
            } catch (PatternSyntaxException e) {
                return false;
            }
        }

        String h = caseSensitive ? haystack : haystack.toLowerCase(Locale.ROOT);
        String n = caseSensitive ? needle : needle.toLowerCase(Locale.ROOT);
        if (n.isEmpty()) return false;
        // Как и в SillyTavern (world-info.js): фразы из нескольких слов ищутся подстрокой
        if (!wholeWords || n.split("\\s+").length > 1) return h.contains(n);

        boolean checkLeft = Character.isLetterOrDigit(n.charAt(0));
        boolean checkRight = Character.isLetterOrDigit(n.charAt(n.length() - 1));
        int from = 0;
        while (true) {
            int idx = h.indexOf(n, from);
            if (idx < 0) return false;
            int end = idx + n.length();
            boolean leftOk = !checkLeft || idx == 0 || !Character.isLetterOrDigit(h.charAt(idx - 1));
            boolean rightOk = !checkRight || end == h.length() || !Character.isLetterOrDigit(h.charAt(end));
            if (leftOk && rightOk) return true;
            from = idx + 1;
        }
    }

    private static String mac(String s, String ch, String user)
    {
        if (s == null || s.isEmpty()) return "";
        return s.replace("{{char}}", ch).replace("{{user}}", user)
                .replace("{{CHAR}}", ch).replace("{{USER}}", user);
    }

    private static String str(JsonObject o, String k)
    {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static int intOr(JsonObject o, String k, int def)
    {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (RuntimeException ex) { return def; }
    }

    private static Integer nullableInt(JsonObject o, String k, Integer def)
    {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (RuntimeException ex) { return def; }
    }

    private static boolean boolOr(JsonObject o, String k, boolean def)
    {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return def;
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isNumber()) return p.getAsInt() != 0;
        return Boolean.parseBoolean(p.getAsString());
    }

    private static Boolean nullableBool(JsonObject o, String k, Boolean def)
    {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isNumber()) return p.getAsInt() != 0;
        return Boolean.parseBoolean(p.getAsString());
    }

    private static int delayLevel(JsonElement e)
    {
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return 0;
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean() ? 1 : 0;
        if (p.isNumber()) return Math.max(0, p.getAsInt());
        return 0;
    }

    private static List<String> strList(JsonObject o, String k)
    {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) return List.of();
        if (e.isJsonPrimitive()) {
            String s = e.getAsString();
            if (s.isBlank()) return List.of();
            List<String> out = new ArrayList<>();
            for (String part : s.split(",")) {
                if (!part.isBlank()) out.add(part.trim());
            }
            return out;
        }
        if (e.isJsonArray()) {
            List<String> out = new ArrayList<>();
            for (JsonElement item : e.getAsJsonArray()) {
                if (item.isJsonPrimitive() && !item.getAsString().isBlank()) out.add(item.getAsString().trim());
            }
            return out;
        }
        return List.of();
    }
}
