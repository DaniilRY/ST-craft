package com.murong.stcraft.tavern;

import com.google.gson.*;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.Tuning;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class TavernClient
{
    private static final Gson GSON = new Gson();
    private static final String GENERATE = "/api/backends/chat-completions/generate";
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "stcraft-tavern");
        t.setDaemon(true);
        return t;
    });

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .cookieHandler(new CookieManager())
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final long CACHE_TTL_MS = 5_000L;

    private record Cached<T>(T value, long expiresAt) {
        boolean fresh() { return System.currentTimeMillis() < expiresAt; }
    }

    private volatile String csrf;
    private volatile String csrfUrl;
    private final Map<String, Cached<TavernCharacter>> cache = new ConcurrentHashMap<>();
    private final Map<String, Cached<List<Lorebook.Entry>>> worldCache = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<?>> chatLocks = new ConcurrentHashMap<>();

    public record TavernGroup(
            String id,
            String name,
            List<String> members,
            List<String> disabledMembers,
            String chatId,
            List<String> chats,
            int autoModeDelay,
            boolean allowSelfResponses,
            JsonObject raw
    ) {}

    public record PresetPrompt(String role, String content) {}

    public record PresetPromptPlan(
            List<PresetPrompt> beforeHistory,
            List<PresetPrompt> afterHistory,
            List<Lorebook.DepthInjection> depthInjections
    ) {
        public static final PresetPromptPlan EMPTY = new PresetPromptPlan(List.of(), List.of(), List.of());
    }

    public record Settings(JsonObject root, JsonObject oai, JsonObject power)
    {
        private static final Set<String> BUILTIN_PROMPT_IDS = Set.of(
                "main", "nsfw", "jailbreak",
                "worldInfoBefore", "worldInfoAfter",
                "charDescription", "charPersonality", "scenario", "personaDescription",
                "dialogueExamples", "chatHistory"
        );
        public List<Persona> personas()
        {
            List<Persona> list = new ArrayList<>();
            JsonObject descs = obj(power, "persona_descriptions");
            for (var e : obj(power, "personas").entrySet())
            {
                list.add(new Persona(e.getKey(), e.getValue().getAsString(),
                        str(obj(descs, e.getKey()), "description")));
            }
            return list;
        }

        public Optional<Persona> persona(String avatar)
        {
            return personas().stream().filter(p -> p.avatar().equals(avatar)).findFirst();
        }

        public String personaLorebook(String personaAvatar)
        {
            if (personaAvatar == null || personaAvatar.isBlank()) return "";
            JsonObject descs = obj(power, "persona_descriptions");
            return str(obj(descs, personaAvatar), "lorebook").trim();
        }

        private JsonObject findPrompt(String id)
        {
            JsonElement ps = oai.get("prompts");
            if (ps != null && ps.isJsonArray())
            {
                for (JsonElement e : ps.getAsJsonArray())
                {
                    if (!e.isJsonObject()) continue;
                    JsonObject p = e.getAsJsonObject();
                    if (id.equals(str(p, "identifier"))) return p;
                }
            }
            return null;
        }

        private JsonArray globalPromptOrder()
        {
            JsonElement po = oai.get("prompt_order");
            if (po == null || !po.isJsonArray()) return null;
            JsonArray arr = po.getAsJsonArray();
            boolean hasGroups = false;
            for (JsonElement group : arr) {
                if (!group.isJsonObject()) continue;
                JsonObject go = group.getAsJsonObject();
                if (go.has("order") && go.get("order").isJsonArray()) {
                    hasGroups = true;
                    // 100001 — глобальный порядок промптов в SillyTavern
                    if (!go.has("character_id") || (int) num(go, "character_id", 0) == 100001) {
                        return go.getAsJsonArray("order");
                    }
                }
            }
            return hasGroups ? null : arr;
        }

        private boolean isPromptEnabled(String id, boolean defaultEnabled)
        {
            JsonArray order = globalPromptOrder();
            if (order != null) {
                for (JsonElement item : order) {
                    if (!item.isJsonObject()) continue;
                    JsonObject io = item.getAsJsonObject();
                    if (id.equals(str(io, "identifier"))) {
                        return !io.has("enabled") || bool(io, "enabled", defaultEnabled);
                    }
                }
            }
            return defaultEnabled;
        }

        /**
         * Извлекает включённые кастомные блоки из prompt_order пресета SillyTavern
         * (блоки до истории, блоки после истории и вставки @Depth с injection_position = 1).
         */
        public PresetPromptPlan customPrompts()
        {
            JsonArray order = globalPromptOrder();
            if (order == null || order.isEmpty()) return PresetPromptPlan.EMPTY;

            List<PresetPrompt> before = new ArrayList<>();
            List<PresetPrompt> after = new ArrayList<>();
            List<Lorebook.DepthInjection> atDepth = new ArrayList<>();
            boolean seenChatHistory = false;

            for (JsonElement item : order) {
                if (!item.isJsonObject()) continue;
                JsonObject io = item.getAsJsonObject();
                String id = str(io, "identifier");
                if (id.isBlank()) continue;
                if ("chatHistory".equals(id)) {
                    seenChatHistory = true;
                    continue;
                }
                if (BUILTIN_PROMPT_IDS.contains(id)) continue;

                JsonObject p = findPrompt(id);
                if (p == null || bool(p, "marker", false)) continue;
                boolean enabled = io.has("enabled")
                        ? bool(io, "enabled", false)
                        : bool(p, "enabled", false);
                if (!enabled) continue;

                String content = str(p, "content").trim();
                if (content.isEmpty()) continue;

                String rawRole = str(p, "role");
                String role = "user".equalsIgnoreCase(rawRole) ? "user"
                        : ("assistant".equalsIgnoreCase(rawRole) ? "assistant" : "system");
                int injPos = (int) num(p, "injection_position", 0);
                if (injPos == 1) {
                    int depth = Math.max(0, (int) num(p, "injection_depth", 4));
                    int injOrder = (int) num(p, "injection_order", 100);
                    atDepth.add(new Lorebook.DepthInjection(depth, role, injOrder, content));
                } else if (seenChatHistory) {
                    after.add(new PresetPrompt(role, content));
                } else {
                    before.add(new PresetPrompt(role, content));
                }
            }
            return new PresetPromptPlan(List.copyOf(before), List.copyOf(after), List.copyOf(atDepth));
        }

        public String mainPrompt()
        {
            return mainPrompt("");
        }

        public String mainPrompt(String charSystemPrompt)
        {
            return buildMainPrompt(charSystemPrompt, "{{char}}");
        }

        public String mainPromptForGroup(String charSystemPrompt, String groupNamesJoined)
        {
            String groupTarget = (groupNamesJoined == null || groupNamesJoined.isBlank()) ? "{{char}}" : groupNamesJoined;
            return buildMainPrompt(charSystemPrompt, groupTarget);
        }

        private String buildMainPrompt(String charSystemPrompt, String charIfNotGroupReplacement)
        {
            JsonObject p = findPrompt("main");
            String base = p != null && !str(p, "content").isBlank()
                    ? str(p, "content")
                    : "Write {{char}}'s next reply in a fictional chat between {{charIfNotGroup}} and {{user}}.";
            base = base.replace("{{charIfNotGroup}}", charIfNotGroupReplacement);

            boolean forbid = p != null && bool(p, "forbid_overrides", false);
            boolean preferChar = bool(power, "prefer_character_prompt", true);
            if (!forbid && preferChar && charSystemPrompt != null && !charSystemPrompt.isBlank()) {
                return applyOverride(base, charSystemPrompt.trim());
            }
            return isPromptEnabled("main", true) ? base : "";
        }

        public String nsfwPrompt()
        {
            if (!isPromptEnabled("nsfw", true)) return "";
            JsonObject p = findPrompt("nsfw");
            return p != null ? str(p, "content").trim() : "";
        }

        public String postHistoryInstructions(String charPhi)
        {
            JsonObject p = findPrompt("jailbreak");
            boolean enabled = isPromptEnabled("jailbreak", true);
            String base = enabled && p != null ? str(p, "content").trim() : "";

            boolean forbid = p != null && bool(p, "forbid_overrides", false);
            boolean preferChar = bool(power, "prefer_character_jailbreak", true);
            if (!forbid && preferChar && charPhi != null && !charPhi.isBlank()) {
                return applyOverride(base, charPhi.trim());
            }
            return base;
        }

        private static String applyOverride(String original, String overrideText)
        {
            if (overrideText.toLowerCase(Locale.ROOT).contains("{{original}}")) {
                return overrideText.replaceAll("(?i)\\{\\{original\\}\\}", Matcher.quoteReplacement(original)).trim();
            }
            return overrideText;
        }

        public String newChatPrompt()
        {
            String s = str(oai, "new_chat_prompt");
            return s.isBlank() ? "[Start a new Chat]" : s;
        }

        public String newGroupChatPrompt()
        {
            String s = str(oai, "new_group_chat_prompt");
            return s.isBlank() ? "[Start a new group chat. Group members: {{group}}]" : s;
        }

        public String groupNudgePrompt()
        {
            String s = str(oai, "group_nudge_prompt");
            return s.isBlank() ? "[Write the next reply only as {{char}}.]" : s;
        }

        public String newExampleChatPrompt()
        {
            String s = str(oai, "new_example_chat_prompt");
            return s.isBlank() ? "[Example Chat]" : s;
        }

        public String wiFormat()
        {
            String s = str(oai, "wi_format");
            return s.isBlank() ? "{0}" : s;
        }

        public String source()
        {
            return str(oai, "chat_completion_source");
        }

        public String model()
        {
            String src = source();
            if (src.isBlank()) return "";
            return str(oai, src.equals("makersuite") ? "google_model" : src + "_model");
        }
    }

    private CompletableFuture<Void> ensureToken()
    {
        String baseUrl = Tuning.tavernUrl();
        if (csrf != null && baseUrl.equals(csrfUrl)) return CompletableFuture.completedFuture(null);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/csrf-token"))
                .timeout(Duration.ofSeconds(5)).GET().build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).thenAccept(r -> {
            if (r.statusCode() != 200)
            {
                throw new TavernException("stcraft.error.csrf", String.valueOf(r.statusCode()));
            }
            csrf = JsonParser.parseString(r.body()).getAsJsonObject().get("token").getAsString();
            csrfUrl = baseUrl;
        });
    }

    public CompletableFuture<JsonElement> post(String path, JsonElement body)
    {
        long t0 = System.currentTimeMillis();
        return ensureToken().thenCompose(v -> {
            HttpRequest req = HttpRequest.newBuilder(URI.create(Tuning.tavernUrl() + path))
                    .timeout(Duration.ofSeconds(Tuning.tavernTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("x-csrf-token", csrf)
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                    .build();
            return http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        }).thenApply(r -> {
            if (r.statusCode() == 403) csrf = null;
            if (r.statusCode() / 100 != 2)
            {
                throw new TavernException("stcraft.error.http", String.valueOf(r.statusCode()), trim(r.body()));
            }
            if (r.body().isBlank()) return (JsonElement) JsonNull.INSTANCE;
            try
            {
                return JsonParser.parseString(r.body());
            }
            catch (JsonSyntaxException ex)
            {
                return new JsonPrimitive(r.body());
            }
        }).whenComplete((r, e) -> STCraft.LOGGER.info("Tavern {} -> {} in {} ms",
                path, e == null ? "ok" : rootOf(e).toString(), System.currentTimeMillis() - t0)
        ).exceptionally(e -> { throw wrap(path, e); });
    }

    public CompletableFuture<Boolean> ping()
    {
        csrf = null;
        return ensureToken().thenApply(v -> true);
    }

    private static TavernCharacter parseCharacter(JsonObject o)
    {
        JsonObject data = obj(o, "data");
        JsonObject ext = obj(data, "extensions");
        JsonObject dp = obj(ext, "depth_prompt");

        String avatar = str(o, "avatar");
        String notes = str(o, "creator_notes");
        if (notes.isEmpty()) notes = str(o, "creatorcomment");

        String world = str(ext, "world");
        if (world.isBlank()) world = str(o, "world");

        int depthVal = dp.has("depth") ? (int) num(dp, "depth", 4) : 4;
        String depthRole = str(dp, "role");
        if (depthRole.isBlank()) depthRole = "system";

        List<Lorebook.Entry> embedded = data.has("character_book")
                ? Lorebook.parseBook("card:" + avatar, data.get("character_book"))
                : List.of();

        return new TavernCharacter(
                str(o, "name"),
                avatar,
                str(o, "description"),
                str(o, "personality"),
                str(o, "scenario"),
                str(o, "first_mes"),
                str(o, "mes_example"),
                str(o, "system_prompt"),
                str(o, "post_history_instructions"),
                notes,
                str(dp, "prompt"),
                depthVal,
                depthRole,
                world.trim(),
                embedded,
                str(o, "chat")
        );
    }

    public CompletableFuture<List<TavernCharacter>> listCharacters()
    {
        return post("/api/characters/all", new JsonObject()).thenApply(json -> {
            List<TavernCharacter> list = new ArrayList<>();
            long exp = System.currentTimeMillis() + CACHE_TTL_MS;
            for (JsonElement e : json.getAsJsonArray())
            {
                JsonObject o = e.getAsJsonObject();
                TavernCharacter c = parseCharacter(o);
                list.add(c);
                if (!bool(o, "shallow", false)) {
                    cache.put(c.avatar(), new Cached<>(c, exp));
                }
            }
            return list;
        });
    }

    public CompletableFuture<TavernCharacter> getCharacter(String avatar)
    {
        Cached<TavernCharacter> c = cache.get(avatar);
        if (c != null && c.fresh()) return CompletableFuture.completedFuture(c.value());

        JsonObject req = new JsonObject();
        req.addProperty("avatar_url", avatar);
        return post("/api/characters/get", req).thenApply(json -> {
            if (!json.isJsonObject()) throw new TavernException("stcraft.error.character_not_found", avatar);
            TavernCharacter parsed = parseCharacter(json.getAsJsonObject());
            cache.put(avatar, new Cached<>(parsed, System.currentTimeMillis() + CACHE_TTL_MS));
            return parsed;
        });
    }

    public CompletableFuture<List<Lorebook.Entry>> getWorldInfo(String worldName)
    {
        if (worldName == null || worldName.isBlank()) {
            return CompletableFuture.completedFuture(List.of());
        }
        Cached<List<Lorebook.Entry>> cached = worldCache.get(worldName);
        if (cached != null && cached.fresh()) {
            return CompletableFuture.completedFuture(cached.value());
        }
        JsonObject req = new JsonObject();
        req.addProperty("name", worldName);
        return post("/api/worldinfo/get", req)
                .thenApply(json -> {
                    List<Lorebook.Entry> entries = Lorebook.parseBook(worldName, json);
                    worldCache.put(worldName, new Cached<>(entries, System.currentTimeMillis() + CACHE_TTL_MS));
                    return entries;
                })
                .exceptionally(err -> {
                    STCraft.LOGGER.warn("Failed to load World Info '{}': {}", worldName, rootOf(err).toString());
                    return List.of();
                });
    }

    public CompletableFuture<Map<String, List<Lorebook.Entry>>> getWorldInfos(Collection<String> names)
    {
        if (names == null || names.isEmpty()) {
            return CompletableFuture.completedFuture(Map.of());
        }
        Map<String, CompletableFuture<List<Lorebook.Entry>>> futures = new LinkedHashMap<>();
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                futures.putIfAbsent(name, getWorldInfo(name));
            }
        }
        return CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new))
                .thenApply(v -> {
                    Map<String, List<Lorebook.Entry>> out = new LinkedHashMap<>();
                    futures.forEach((k, f) -> out.put(k, f.join()));
                    return out;
                });
    }

    public CompletableFuture<TavernChat> getChat(String avatar, String charName, String fileName)
    {
        JsonObject req = new JsonObject();
        req.addProperty("avatar_url", avatar);
        req.addProperty("file_name", fileName);
        if (charName != null && !charName.isBlank()) req.addProperty("ch_name", charName);
        return post("/api/chats/get", req).thenApply(TavernChat::parse);
    }

    public CompletableFuture<Void> saveChat(TavernCharacter ch, String fileName, TavernChat chat)
    {
        JsonObject req = new JsonObject();
        req.addProperty("avatar_url", ch.avatar());
        req.addProperty("file_name", fileName);
        if (!ch.name().isBlank()) req.addProperty("ch_name", ch.name());
        req.add("chat", chat.toJsonArray());
        return post("/api/chats/save", req).thenCompose(v -> ensureActiveChat(ch, fileName));
    }

    public CompletableFuture<Void> ensureActiveChat(TavernCharacter ch, String fileName)
    {
        if (fileName == null || fileName.isBlank() || fileName.equals(ch.activeChat())) {
            return CompletableFuture.completedFuture(null);
        }
        JsonObject req = new JsonObject();
        req.addProperty("avatar", ch.avatar());
        req.addProperty("chat", fileName);
        return post("/api/characters/merge-attributes", req)
                .thenAccept(v -> cache.remove(ch.avatar()))
                .exceptionally(err -> {
                    STCraft.LOGGER.warn("Failed to update active chat '{}' for '{}': {}",
                            fileName, ch.avatar(), rootOf(err).toString());
                    return null;
                });
    }

    public <T> CompletableFuture<T> withChatLock(String key, java.util.function.Supplier<CompletableFuture<T>> task)
    {
        CompletableFuture<T> next = new CompletableFuture<>();
        CompletableFuture<?> prev = chatLocks.put(key, next);
        Runnable start = () -> {
            try {
                task.get().whenComplete((res, err) -> {
                    if (err != null) next.completeExceptionally(err);
                    else next.complete(res);
                });
            } catch (Throwable t) {
                next.completeExceptionally(t);
            }
        };
        if (prev == null) start.run();
        else prev.whenComplete((r, e) -> start.run());
        next.whenComplete((r, e) -> chatLocks.remove(key, next));
        return next;
    }

    private static TavernGroup parseGroup(JsonObject o)
    {
        String id = o.has("id") && o.get("id").isJsonPrimitive() ? o.get("id").getAsString() : "";
        String name = str(o, "name");
        List<String> members = new ArrayList<>();
        if (o.has("members") && o.get("members").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("members")) {
                if (el.isJsonPrimitive() && !el.getAsString().isBlank()) members.add(el.getAsString());
            }
        }
        List<String> disabled = new ArrayList<>();
        if (o.has("disabled_members") && o.get("disabled_members").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("disabled_members")) {
                if (el.isJsonPrimitive() && !el.getAsString().isBlank()) disabled.add(el.getAsString());
            }
        }
        String chatId = o.has("chat_id") && o.get("chat_id").isJsonPrimitive() ? o.get("chat_id").getAsString() : id;
        List<String> chats = new ArrayList<>();
        if (o.has("chats") && o.get("chats").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("chats")) {
                if (el.isJsonPrimitive() && !el.getAsString().isBlank()) chats.add(el.getAsString());
            }
        }
        if (chats.isEmpty() && !chatId.isBlank()) chats.add(chatId);
        int delay = Math.max(1, (int) num(o, "auto_mode_delay", 5));
        boolean allowSelf = bool(o, "allow_self_responses", false);
        return new TavernGroup(id, name, List.copyOf(members), List.copyOf(disabled),
                chatId, List.copyOf(chats), delay, allowSelf, o.deepCopy());
    }

    public CompletableFuture<List<TavernGroup>> listGroups()
    {
        return post("/api/groups/all", new JsonObject()).thenApply(json -> {
            if (!json.isJsonArray()) return List.of();
            List<TavernGroup> list = new ArrayList<>();
            for (JsonElement el : json.getAsJsonArray()) {
                if (el.isJsonObject()) list.add(parseGroup(el.getAsJsonObject()));
            }
            return list;
        });
    }

    public CompletableFuture<TavernGroup> createGroup(
            String name,
            String chatId,
            Collection<String> members,
            Collection<String> disabledMembers,
            int autoModeDelay,
            boolean allowSelfResponses
    ) {
        JsonObject req = new JsonObject();
        req.addProperty("name", name);
        JsonArray mArr = new JsonArray();
        for (String m : members) mArr.add(m);
        req.add("members", mArr);
        req.addProperty("avatar_url", "img/ai4.png");
        req.addProperty("allow_self_responses", allowSelfResponses);
        req.addProperty("activation_strategy", 0);
        req.addProperty("generation_mode", 0);
        JsonArray dArr = new JsonArray();
        for (String d : disabledMembers) dArr.add(d);
        req.add("disabled_members", dArr);
        req.addProperty("fav", false);
        req.addProperty("chat_id", chatId);
        JsonArray cArr = new JsonArray();
        cArr.add(chatId);
        req.add("chats", cArr);
        req.addProperty("auto_mode_delay", Math.max(1, autoModeDelay));
        req.addProperty("generation_mode_join_prefix", "");
        req.addProperty("generation_mode_join_suffix", "");

        return post("/api/groups/create", req).thenCompose(json -> {
            if (!json.isJsonObject()) throw new TavernException("stcraft.error.bad_format", json.toString());
            TavernGroup created = parseGroup(json.getAsJsonObject());
            return getGroupChat(created.chatId()).thenCompose(existing -> {
                if (existing.existsOnServer()) return CompletableFuture.completedFuture(created);
                existing.markTainted();
                return saveGroupChat(created.chatId(), existing, false).thenApply(v -> created);
            });
        });
    }

    public CompletableFuture<Void> editGroup(JsonObject groupJson)
    {
        return post("/api/groups/edit", groupJson).thenAccept(v -> {});
    }

    public CompletableFuture<Void> deleteGroup(String groupId)
    {
        if (groupId == null || groupId.isBlank()) return CompletableFuture.completedFuture(null);
        JsonObject req = new JsonObject();
        req.addProperty("id", groupId);
        return post("/api/groups/delete", req).thenAccept(v -> {});
    }

    public CompletableFuture<TavernChat> getGroupChat(String chatId)
    {
        JsonObject req = new JsonObject();
        req.addProperty("id", chatId);
        return post("/api/chats/group/get", req).thenApply(TavernChat::parse);
    }

    public CompletableFuture<Void> saveGroupChat(String chatId, TavernChat chat, boolean force)
    {
        chat.markTainted();
        JsonObject req = new JsonObject();
        req.addProperty("id", chatId);
        req.add("chat", chat.toJsonArray());
        req.addProperty("force", force);
        return post("/api/chats/group/save", req).thenAccept(v -> {});
    }

    public CompletableFuture<Settings> getSettings()
    {
        return post("/api/settings/get", new JsonObject()).thenApply(json -> {
            JsonObject res = json.getAsJsonObject();
            JsonElement s = res.get("settings");
            if (s == null) throw new TavernException("stcraft.error.settings_format", res.keySet().toString());
            JsonObject root = s.isJsonPrimitive()
                    ? JsonParser.parseString(s.getAsString()).getAsJsonObject()
                    : s.getAsJsonObject();
            return new Settings(root, obj(root, "oai_settings"), obj(root, "power_user"));
        });
    }

    public CompletableFuture<String> generate(JsonArray messages, String charName, String userName, Settings st, boolean stream, Consumer<String> onDelta)
    {
        return generate(messages, charName, userName, List.of(), st, stream, onDelta);
    }

    public CompletableFuture<String> generate(JsonArray messages, String charName, String userName, List<String> groupNames, Settings st, boolean stream, Consumer<String> onDelta)
    {
        JsonObject oai = st.oai();
        String source = st.source();
        String model = st.model();
        if (source.isBlank() || model.isBlank())
        {
            return CompletableFuture.failedFuture(new TavernException("stcraft.error.no_model"));
        }

        JsonObject b = new JsonObject();
        b.addProperty("type", "normal");
        b.add("messages", messages);
        b.addProperty("model", model);
        b.addProperty("temperature", num(oai, "temp_openai", 1));
        b.addProperty("frequency_penalty", num(oai, "freq_pen_openai", 0));
        b.addProperty("presence_penalty", num(oai, "pres_pen_openai", 0));
        b.addProperty("top_p", num(oai, "top_p_openai", 1));
        b.addProperty("top_k", (int) num(oai, "top_k_openai", 0));
        //b.addProperty("max_tokens", (int) num(oai, "openai_max_tokens", 300));
        b.addProperty("max_tokens", Math.max((int) num(oai, "openai_max_tokens", 300), Tuning.minReplyTokens()));
        b.addProperty("stream", stream);
        b.addProperty("chat_completion_source", source);
        b.addProperty("user_name", userName);
        b.addProperty("char_name", charName);
        JsonArray gNames = new JsonArray();
        if (groupNames != null) {
            for (String gn : groupNames) {
                if (gn != null && !gn.isBlank()) gNames.add(gn);
            }
        }
        b.add("group_names", gNames);
        b.addProperty("include_reasoning", oai.has("show_thoughts") && oai.get("show_thoughts").getAsBoolean());
        String effort = effort(source, str(oai, "reasoning_effort"));

        if (!effort.isEmpty()) b.addProperty("reasoning_effort", effort);

        b.addProperty("enable_web_search", false);
        b.addProperty("request_images", false);
        b.addProperty("custom_prompt_post_processing", str(oai, "custom_prompt_post_processing"));
        b.add("stop", new JsonArray());
        b.addProperty("use_sysprompt", oai.has("use_sysprompt") && oai.get("use_sysprompt").getAsBoolean());

        for (String k : List.of("custom_url", "custom_include_body", "custom_exclude_body", "custom_include_headers", "reverse_proxy", "proxy_password"))
        {
            if (oai.has(k) && oai.get(k).isJsonPrimitive()) b.addProperty(k, oai.get(k).getAsString());
        }

        return run(b, stream, onDelta).exceptionallyCompose(e -> {
            TavernException te = TavernException.of(e);
            if (b.has("reasoning_effort") && te.key().equals("stcraft.error.http"))
            {
                STCraft.LOGGER.warn("Retry without reasoning_effort: {}", te.getMessage());
                b.remove("reasoning_effort");
                return run(b, stream, onDelta);
            }
            return CompletableFuture.failedFuture(e);
        });
    }

    private CompletableFuture<String> run(JsonObject b, boolean stream, Consumer<String> onDelta)
    {
        return stream ? stream(b, onDelta)
                : post(GENERATE, b).thenApply(TavernClient::extractText);
    }

    private CompletableFuture<String> stream(JsonObject b, Consumer<String> onDelta)
    {
        return ensureToken().thenApplyAsync(v -> {
            HttpRequest req = HttpRequest.newBuilder(URI.create(Tuning.tavernUrl() + GENERATE))
                    .timeout(Duration.ofSeconds(Tuning.tavernTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("x-csrf-token", csrf)
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(b)))
                    .build();
            try
            {
                HttpResponse<Stream<String>> r = http.send(req, HttpResponse.BodyHandlers.ofLines());
                try (Stream<String> lines = r.body())
                {
                    if (r.statusCode() == 403) csrf = null;
                    if (r.statusCode() / 100 != 2)
                    {
                        String body = lines.collect(Collectors.joining("\n"));
                        throw new TavernException("stcraft.error.http", String.valueOf(r.statusCode()), trim(body));
                    }
                    return readStream(lines, onDelta);
                }
            }
            catch (IOException e)
            {
                throw new CompletionException(e);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new CompletionException(e);
            }
        }, IO).exceptionally(e -> { throw wrap(GENERATE, e); });
    }

    private static String readStream(Stream<String> lines, Consumer<String> onDelta)
    {
        StringBuilder all = new StringBuilder();
        StringBuilder raw = new StringBuilder();
        boolean logged = false;

        for (Iterator<String> it = lines.iterator(); it.hasNext(); )
        {
            String line = it.next();
            if (raw.length() < 20000) raw.append(line).append('\n');
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if (data.isEmpty() || data.equals("[DONE]")) continue;
            String delta = deltaOf(data);

            if (delta == null)
            {
                if (!logged)
                {
                    STCraft.LOGGER.warn("Unrecognized stream chunk: {}", trim(data));
                    logged = true;
                }
                continue;
            }
            if (!delta.isEmpty())
            {
                all.append(delta);
                onDelta.accept(delta);
            }
        }
        if (all.isEmpty() && !raw.isEmpty())
        {
            try
            {
                String t = extractText(JsonParser.parseString(raw.toString()));
                if (!t.isEmpty())
                {
                    all.append(t);
                    onDelta.accept(t);
                }
            } catch (RuntimeException e)
            {
                throw new TavernException("stcraft.error.bad_format", trim(raw.toString()));
            }
        }
        return all.toString();
    }

    private static String deltaOf(String data)
    {
        JsonObject o;
        try
        {
            o = JsonParser.parseString(data).getAsJsonObject();
        } catch (RuntimeException e)
        {
            return null;
        }
        if (o.has("error")) throw new TavernException("stcraft.error.generic", trim(data));
        if (o.has("choices") && o.get("choices").isJsonArray())
        { // OpenAI
            JsonArray a = o.getAsJsonArray("choices");
            if (a.isEmpty()) return "";
            JsonObject c = a.get(0).getAsJsonObject();
            String t = str(obj(c, "delta"), "content");
            return t.isEmpty() ? str(c, "text") : t;
        }
        if (o.has("candidates") && o.get("candidates").isJsonArray())
        { // Gemini
            JsonArray a = o.getAsJsonArray("candidates");
            if (a.isEmpty()) return "";
            JsonElement parts = obj(a.get(0).getAsJsonObject(), "content").get("parts");
            StringBuilder sb = new StringBuilder();
            if (parts != null && parts.isJsonArray())
            {
                for (JsonElement p : parts.getAsJsonArray())
                {
                    JsonObject po = p.getAsJsonObject();
                    boolean thought = po.has("thought") && po.get("thought").getAsBoolean();
                    if (!thought && po.has("text")) sb.append(po.get("text").getAsString());
                }
            }
            return sb.toString();
        }
        if (o.has("type"))
        {
            return "content_block_delta".equals(str(o, "type")) ? str(obj(o, "delta"), "text") : "";
        }
        return null;
    }

    private static String extractText(JsonElement json)
    {
        JsonObject o = json.getAsJsonObject();
        if (o.has("choices"))
        {
            JsonObject msg = o.getAsJsonArray("choices").get(0).getAsJsonObject().getAsJsonObject("message");
            return msg.get("content").getAsString();
        }
        if (o.has("candidates"))
        {
            JsonArray parts = o.getAsJsonArray("candidates").get(0).getAsJsonObject()
                    .getAsJsonObject("content").getAsJsonArray("parts");
            StringBuilder sb = new StringBuilder();
            for (JsonElement p : parts)
            {
                JsonObject po = p.getAsJsonObject();
                boolean thought = po.has("thought") && po.get("thought").getAsBoolean();
                if (!thought && po.has("text")) sb.append(po.get("text").getAsString());
            }
            return sb.toString();
        }
        throw new TavernException("stcraft.error.bad_format", trim(json.toString()));
    }

    private static CompletionException wrap(String path, Throwable e)
    {
        TavernException found = TavernException.find(e);
        if (found != null) return new CompletionException(found);
        Throwable r = rootOf(e);
        return new CompletionException(new TavernException("stcraft.error.request", path,
                r.getMessage() != null ? r.getMessage() : r.toString()));
    }

    private static Throwable rootOf(Throwable t)
    {
        while (t.getCause() != null) t = t.getCause();
        return t;
    }

    private static String effort(String source, String v)
    {
        if (v.isBlank() || v.equals("auto")) return "";
        if (source.equals("makersuite")) return v;
        return v.equals("min") ? "minimal" : v;
    }

    private static String str(JsonObject o, String k)
    {
        JsonElement e = o.get(k);
        String top = e != null && e.isJsonPrimitive() ? e.getAsString() : "";
        if (top.isEmpty() && o.has("data") && o.get("data").isJsonObject())
        {
            JsonElement de = o.getAsJsonObject("data").get(k);
            if (de != null && de.isJsonPrimitive()) return de.getAsString();
        }
        return top;
    }

    private static JsonObject obj(JsonObject o, String k)
    {
        JsonElement e = o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static double num(JsonObject o, String k, double def)
    {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsDouble() : def;
    }

    private static boolean bool(JsonObject o, String k, boolean def)
    {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return def;
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isNumber()) return p.getAsInt() != 0;
        return Boolean.parseBoolean(p.getAsString());
    }

    private static String trim(String s)
    {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}