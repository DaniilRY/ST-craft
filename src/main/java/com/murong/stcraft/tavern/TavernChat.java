package com.murong.stcraft.tavern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.murong.stcraft.network.ChatLine;
import com.murong.stcraft.network.GroupChatLine;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Представление .jsonl-файла чата SillyTavern (заголовок chat_metadata + массив реплик). */
public final class TavernChat
{
    private final JsonObject header;
    private final List<JsonObject> messages;
    private final boolean existsOnServer;

    public TavernChat(JsonObject header, List<JsonObject> messages)
    {
        this(header, messages, false);
    }

    public TavernChat(JsonObject header, List<JsonObject> messages, boolean existsOnServer)
    {
        this.header = header;
        this.messages = messages;
        this.existsOnServer = existsOnServer;
    }

    /** Существовал ли .jsonl-файл на сервере Таверны на момент загрузки. */
    public boolean existsOnServer()
    {
        return existsOnServer;
    }

    public TavernChat copy()
    {
        List<JsonObject> copied = new ArrayList<>(messages.size());
        for (JsonObject m : messages) copied.add(m.deepCopy());
        return new TavernChat(header.deepCopy(), copied, existsOnServer);
    }

    public static TavernChat parse(JsonElement json)
    {
        if (json == null || json.isJsonNull() || json.isJsonPrimitive()) {
            throw new TavernException("stcraft.error.bad_format", json == null ? "null" : trim(json.toString()));
        }
        if (json.isJsonObject()) {
            JsonObject obj = json.getAsJsonObject();
            // SillyTavern возвращает пустой объект {}, когда файла чата ещё нет на диске
            if (obj.size() == 0) {
                return new TavernChat(defaultHeader(), new ArrayList<>(), false);
            }
            if (obj.has("error") && obj.get("error").isJsonPrimitive()) {
                throw new TavernException("stcraft.error.generic", trim(obj.get("error").getAsString()));
            }
            throw new TavernException("stcraft.error.bad_format", trim(obj.toString()));
        }
        if (!json.isJsonArray()) {
            throw new TavernException("stcraft.error.bad_format", trim(json.toString()));
        }

        JsonArray arr = json.getAsJsonArray();
        if (arr.isEmpty()) {
            return new TavernChat(defaultHeader(), new ArrayList<>(), false);
        }

        List<JsonObject> msgs = new ArrayList<>(arr.size());
        JsonObject hdr = null;

        for (int i = 0; i < arr.size(); i++) {
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonObject()) {
                throw new TavernException("stcraft.error.bad_format", trim(String.valueOf(el)));
            }
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("error") && !obj.has("mes") && !obj.has("chat_metadata")) {
                throw new TavernException("stcraft.error.generic", trim(obj.toString()));
            }
            boolean isHeader = obj.has("chat_metadata")
                    || (!obj.has("mes") && (obj.has("user_name") || obj.has("character_name") || obj.has("create_date")));
            if (i == 0 && isHeader) {
                hdr = ensureIntegrity(obj.deepCopy());
            } else if (obj.has("mes")) {
                msgs.add(obj.deepCopy());
            } else if (i == 0 && arr.size() == 1) {
                throw new TavernException("stcraft.error.bad_format", trim(obj.toString()));
            }
        }
        if (hdr == null) hdr = defaultHeader();
        return new TavernChat(hdr, msgs, true);
    }

    private static String trim(String s)
    {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private static JsonObject defaultHeader()
    {
        JsonObject h = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("integrity", UUID.randomUUID().toString());
        h.add("chat_metadata", meta);
        h.addProperty("user_name", "unused");
        h.addProperty("character_name", "unused");
        return h;
    }

    private static JsonObject ensureIntegrity(JsonObject hdr)
    {
        JsonObject meta = hdr.has("chat_metadata") && hdr.get("chat_metadata").isJsonObject()
                ? hdr.getAsJsonObject("chat_metadata")
                : new JsonObject();
        if (!meta.has("integrity") || !meta.get("integrity").isJsonPrimitive()
                || meta.get("integrity").getAsString().isBlank()) {
            meta.addProperty("integrity", UUID.randomUUID().toString());
        }
        hdr.add("chat_metadata", meta);
        return hdr;
    }

    public JsonArray toJsonArray()
    {
        JsonArray arr = new JsonArray();
        arr.add(header);
        for (JsonObject m : messages) arr.add(m);
        return arr;
    }

    public List<ChatLine> toChatLines()
    {
        List<ChatLine> out = new ArrayList<>(messages.size());
        if (header.has("chat_metadata") && header.get("chat_metadata").isJsonObject()) {
            readNotices(header.getAsJsonObject("chat_metadata"), out);
        }
        for (JsonObject m : messages) {
            if (bool(m, "is_system", false)) continue;
            boolean isUser = bool(m, "is_user", false);
            out.add(new ChatLine(isUser ? ChatLine.PLAYER : ChatLine.COMPANION, str(m, "mes")));
            if (m.has("extra") && m.get("extra").isJsonObject()) {
                readNotices(m.getAsJsonObject("extra"), out);
            }
        }
        return out;
    }

    private static void readNotices(JsonObject container, List<ChatLine> out)
    {
        if (!container.has("stcraft_notices") || !container.get("stcraft_notices").isJsonArray()) return;
        for (JsonElement el : container.getAsJsonArray("stcraft_notices")) {
            if (!el.isJsonObject()) continue;
            JsonObject n = el.getAsJsonObject();
            String key = str(n, "key");
            if (key.isBlank()) continue;
            int role = n.has("role") && n.get("role").isJsonPrimitive() ? n.get("role").getAsInt() : ChatLine.SYSTEM;
            List<String> args = new ArrayList<>();
            if (n.has("args") && n.get("args").isJsonArray()) {
                for (JsonElement a : n.getAsJsonArray("args")) {
                    if (a.isJsonPrimitive()) args.add(a.getAsString());
                }
            }
            out.add(new ChatLine(role, key, args));
        }
    }

    /** Прикрепляет системную пометку мода (например, смену режима следования) к текущей реплике в extra, не засоряя веб-чат Таверны. */
    public void appendNotice(ChatLine line)
    {
        if (line == null || (line.role() != ChatLine.SYSTEM && line.role() != ChatLine.INFO)) return;
        JsonObject target;
        if (!messages.isEmpty()) {
            JsonObject last = messages.get(messages.size() - 1);
            if (!last.has("extra") || !last.get("extra").isJsonObject()) {
                last.add("extra", new JsonObject());
            }
            target = last.getAsJsonObject("extra");
        } else {
            if (!header.has("chat_metadata") || !header.get("chat_metadata").isJsonObject()) {
                header.add("chat_metadata", new JsonObject());
            }
            target = header.getAsJsonObject("chat_metadata");
        }
        JsonArray arr = target.has("stcraft_notices") && target.get("stcraft_notices").isJsonArray()
                ? target.getAsJsonArray("stcraft_notices")
                : new JsonArray();
        JsonObject n = new JsonObject();
        n.addProperty("role", line.role());
        n.addProperty("key", line.text());
        if (!line.args().isEmpty()) {
            JsonArray a = new JsonArray();
            for (String s : line.args()) a.add(s);
            n.add("args", a);
        }
        arr.add(n);
        target.add("stcraft_notices", arr);
    }

    public List<ChatLine> recentChatLines(int limit)
    {
        List<ChatLine> all = toChatLines();
        if (limit <= 0 || all.size() <= limit) return all;
        return List.copyOf(all.subList(all.size() - limit, all.size()));
    }

    public boolean isEmpty()
    {
        for (JsonObject m : messages) {
            if (!bool(m, "is_system", false)) return false;
        }
        return true;
    }

    public boolean hasPlayerMessage()
    {
        for (JsonObject m : messages) {
            if (!bool(m, "is_system", false) && bool(m, "is_user", false)) return true;
        }
        return false;
    }

    private static String nowIso()
    {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    public void appendUser(Persona persona, String text)
    {
        JsonObject m = new JsonObject();
        m.addProperty("name", persona.name());
        m.addProperty("is_user", true);
        m.addProperty("is_system", false);
        m.addProperty("send_date", nowIso());
        m.addProperty("mes", text);
        m.add("extra", new JsonObject());
        if (persona.avatar() != null && !persona.avatar().isBlank()) {
            String encoded = URLEncoder.encode(persona.avatar(), StandardCharsets.UTF_8).replace("+", "%20");
            m.addProperty("force_avatar", "/thumbnail?type=persona&file=" + encoded);
        }
        messages.add(m);
    }

    /** Настройки Author's Note из заголовка chat_metadata конкретного .jsonl-чата SillyTavern. */
    public record AuthorNote(String prompt, int interval, int depth, int position, String role)
    {
        public static final AuthorNote EMPTY = new AuthorNote("", 0, 4, 1, "system");

        public boolean isActiveForTurn(int dialogueCount)
        {
            if (prompt == null || prompt.isBlank() || interval <= 0) return false;
            return interval == 1 || (dialogueCount % interval == 0);
        }
    }

    public AuthorNote authorNote()
    {
        if (!header.has("chat_metadata") || !header.get("chat_metadata").isJsonObject()) {
            return AuthorNote.EMPTY;
        }
        JsonObject meta = header.getAsJsonObject("chat_metadata");
        String prompt = str(meta, "note_prompt").trim();
        if (prompt.isEmpty()) return AuthorNote.EMPTY;
        int interval = intVal(meta, "note_interval", 1);
        int depth = Math.max(0, intVal(meta, "note_depth", 4));
        int position = intVal(meta, "note_position", 1); // 0 = before scenario, 1 = in-chat @ depth, 2 = after scenario
        int roleCode = intVal(meta, "note_role", 0);
        String role = switch (roleCode) {
            case 1 -> "user";
            case 2 -> "assistant";
            default -> "system";
        };
        return new AuthorNote(prompt, interval, depth, position, role);
    }

    /** Элемент истории группового чата с именем и карточкой говорящего. */
    public record GroupEntry(boolean isUser, String speakerName, String originalAvatar, String text) {}

    public void markTainted()
    {
        if (!header.has("chat_metadata") || !header.get("chat_metadata").isJsonObject()) {
            header.add("chat_metadata", new JsonObject());
        }
        header.getAsJsonObject("chat_metadata").addProperty("tainted", true);
    }

    public List<GroupEntry> toGroupEntries()
    {
        List<GroupEntry> out = new ArrayList<>(messages.size());
        for (JsonObject m : messages) {
            if (bool(m, "is_system", false)) continue;
            boolean isUser = bool(m, "is_user", false);
            out.add(new GroupEntry(isUser, str(m, "name"), str(m, "original_avatar"), str(m, "mes")));
        }
        return out;
    }

    public List<GroupChatLine> toGroupChatLines()
    {
        List<GroupChatLine> out = new ArrayList<>(messages.size());
        if (header.has("chat_metadata") && header.get("chat_metadata").isJsonObject()) {
            List<ChatLine> notices = new ArrayList<>();
            readNotices(header.getAsJsonObject("chat_metadata"), notices);
            for (ChatLine n : notices) out.add(GroupChatLine.fromNotice(n));
        }
        for (JsonObject m : messages) {
            if (bool(m, "is_system", false)) continue;
            boolean isUser = bool(m, "is_user", false);
            out.add(new GroupChatLine(isUser ? ChatLine.PLAYER : ChatLine.COMPANION, str(m, "name"), str(m, "mes")));
            if (m.has("extra") && m.get("extra").isJsonObject()) {
                List<ChatLine> notices = new ArrayList<>();
                readNotices(m.getAsJsonObject("extra"), notices);
                for (ChatLine n : notices) out.add(GroupChatLine.fromNotice(n));
            }
        }
        return out;
    }

    public List<GroupChatLine> recentGroupChatLines(int limit)
    {
        List<GroupChatLine> all = toGroupChatLines();
        if (limit <= 0 || all.size() <= limit) return all;
        return List.copyOf(all.subList(all.size() - limit, all.size()));
    }

    /** Удаляет последний пакет ответов персонажей группы (по gen_id или одиночный хвост) перед перегенерацией. */
    public boolean removeTrailingGroupBatch()
    {
        long targetGenId = -1L;
        boolean removedAny = false;
        while (!messages.isEmpty()) {
            JsonObject last = messages.get(messages.size() - 1);
            if (bool(last, "is_system", false) || bool(last, "is_user", false)) break;
            long thisGenId = 0L;
            if (last.has("extra") && last.get("extra").isJsonObject()) {
                JsonObject ex = last.getAsJsonObject("extra");
                if (ex.has("gen_id") && ex.get("gen_id").isJsonPrimitive()) {
                    try { thisGenId = ex.get("gen_id").getAsLong(); } catch (RuntimeException ignored) {}
                }
            }
            if (!removedAny) {
                targetGenId = thisGenId;
                messages.remove(messages.size() - 1);
                removedAny = true;
                if (targetGenId <= 0L) break;
            } else if (thisGenId > 0L && thisGenId == targetGenId) {
                messages.remove(messages.size() - 1);
            } else {
                break;
            }
        }
        return removedAny;
    }

    /** Текст последней реплики игрока в чате (или null, если реплик игрока ещё нет). */
    public String lastUserMessageText()
    {
        for (int i = messages.size() - 1; i >= 0; i--) {
            JsonObject m = messages.get(i);
            if (!bool(m, "is_system", false) && bool(m, "is_user", false)) {
                return str(m, "mes");
            }
        }
        return null;
    }

    public void appendGroupCompanion(TavernCharacter ch, String text, String api, String model, long genId)
    {
        String now = nowIso();
        JsonObject extra = new JsonObject();
        if (api != null && !api.isBlank()) extra.addProperty("api", api);
        if (model != null && !model.isBlank()) extra.addProperty("model", model);
        if (genId > 0) extra.addProperty("gen_id", genId);

        JsonObject m = new JsonObject();
        m.addProperty("name", ch.name());
        m.addProperty("is_user", false);
        m.addProperty("is_system", false);
        m.addProperty("send_date", now);
        m.addProperty("mes", text);
        if (ch.avatar() != null && !ch.avatar().isBlank()) {
            m.addProperty("original_avatar", ch.avatar());
            String encoded = URLEncoder.encode(ch.avatar(), StandardCharsets.UTF_8).replace("+", "%20");
            m.addProperty("force_avatar", "/thumbnail?type=avatar&file=" + encoded);
        }

        JsonArray swipes = new JsonArray();
        swipes.add(text);
        m.add("swipes", swipes);
        m.addProperty("swipe_id", 0);

        JsonArray swipeInfo = new JsonArray();
        JsonObject si = new JsonObject();
        si.addProperty("send_date", now);
        si.add("extra", extra.deepCopy());
        swipeInfo.add(si);
        m.add("swipe_info", swipeInfo);

        m.add("extra", extra);
        messages.add(m);
    }

    public void appendCompanion(String charName, String text, String api, String model)
    {
        String now = nowIso();
        JsonObject extra = new JsonObject();
        if (api != null && !api.isBlank()) extra.addProperty("api", api);
        if (model != null && !model.isBlank()) extra.addProperty("model", model);

        JsonObject m = new JsonObject();
        m.addProperty("name", charName);
        m.addProperty("is_user", false);
        m.addProperty("is_system", false);
        m.addProperty("send_date", now);
        m.addProperty("mes", text);

        JsonArray swipes = new JsonArray();
        swipes.add(text);
        m.add("swipes", swipes);
        m.addProperty("swipe_id", 0);

        JsonArray swipeInfo = new JsonArray();
        JsonObject si = new JsonObject();
        si.addProperty("send_date", now);
        si.add("extra", extra.deepCopy());
        swipeInfo.add(si);
        m.add("swipe_info", swipeInfo);

        m.add("extra", extra);
        messages.add(m);
    }

    /** Удаляет последнюю видимую реплику диалога (игрока или персонажа). */
    public boolean removeLastDialogueMessage()
    {
        for (int i = messages.size() - 1; i >= 0; i--) {
            JsonObject m = messages.get(i);
            if (!bool(m, "is_system", false)) {
                messages.remove(i);
                return true;
            }
        }
        return false;
    }

    /** Если последняя видимая реплика принадлежит персонажу, удаляет её перед перегенерацией. */
    public boolean removeTrailingCompanionMessage()
    {
        for (int i = messages.size() - 1; i >= 0; i--) {
            JsonObject m = messages.get(i);
            if (bool(m, "is_system", false)) continue;
            if (!bool(m, "is_user", false)) {
                messages.remove(i);
                return true;
            }
            return false;
        }
        return false;
    }

    private static String str(JsonObject o, String k)
    {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static int intVal(JsonObject o, String k, int def)
    {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) return def;
        try { return e.getAsInt(); } catch (RuntimeException ex) { return def; }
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
}
