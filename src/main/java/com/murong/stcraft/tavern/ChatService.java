package com.murong.stcraft.tavern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.murong.stcraft.Config;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.entity.Relation;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.event.ServerChatEvent;
import com.murong.stcraft.Tuning;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.network.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import java.util.regex.Pattern;

public final class ChatService
{
    private ChatService() {}

    private static final Pattern STOP = Pattern.compile("(?iu)(?<!\\p{L})(стой|стоять|останься|оставайся|жди|подожди|ждать|stay|stop|wait)(?!\\p{L})");
    private static final Pattern RELEASE = Pattern.compile("(?iu)(?<!\\p{L})(свободен|свободна|гуляй|иди гулять|можешь гулять|you are free|you're free)(?!\\p{L})");
    private static final Pattern GIVE_TAIL = Pattern.compile("(?iu)^(\\d+|all|\\*)$");
    private static final Pattern EXAMPLE_SPLIT = Pattern.compile("(?i)<START>");

    private record Ctx(TavernCharacter ch, TavernClient.Settings st) {}

    private static CompletableFuture<Ctx> load(String avatar)
    {
        TavernClient t = TavernCommands.CLIENT;
        return t.getSettings().thenCompose(st -> t.getCharacter(avatar).thenApply(ch -> new Ctx(ch, st)));
    }

    private static void note(ServerPlayer sp, CompanionEntity c, ChatLine line)
    {
        c.addHistory(sp.getUUID(), line);
        tell(sp, c, line);
    }

    public static void open(ServerPlayer sp, CompanionEntity c)
    {
        c.wake();
        UUID id = sp.getUUID();
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        load(c.getAvatar()).whenComplete((ctx, err) -> sp.getServer().execute(() -> {
            Persona pe = err == null ? PersonaService.pick(ctx.st(), sel, nick) : new Persona("", nick, "");
            if (err == null && c.history(id).isEmpty() && !ctx.ch().firstMes().isBlank())
            {
                c.addHistory(id, new ChatLine(ChatLine.COMPANION,
                        mac(ctx.ch().firstMes(), ctx.ch().name(), pe.name())));
            }
            PacketDistributor.sendToPlayer(sp, new OpenChatPayload(c.getId(), c.getName().getString(), pe.name(), List.copyOf(c.history(id))));
            PacketDistributor.sendToPlayer(sp, new AffinityPayload(c.getId(), c.getAffinity(id)));
            if (err != null) tell(sp, c, errorLine(err));
        }));
    }

    private static void reject(ServerPlayer sp, int entityId, String key)
    {
        PacketDistributor.sendToPlayer(sp, new ChatReplyPayload(entityId, new ChatLine(ChatLine.ERROR, key)));
    }

    public static void handleSend(ChatSendPayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            String text = p.text().trim();
            if (text.isEmpty() || text.length() > Tuning.CHAT_INPUT_MAX) return;
            if (!(sp.level().getEntity(p.entityId()) instanceof CompanionEntity c)
                    || c.distanceToSqr(sp) > Tuning.CHAT_RANGE * Tuning.CHAT_RANGE) {
                reject(sp, p.entityId(), "stcraft.chat.too_far");
                return;
            }
            send(sp, c, text);
        });
    }

    public static void handleAction(ChatActionPayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            if (!(sp.level().getEntity(p.entityId()) instanceof CompanionEntity c)
                    || c.distanceToSqr(sp) > Tuning.CHAT_RANGE * Tuning.CHAT_RANGE) {
                reject(sp, p.entityId(), "stcraft.chat.too_far");
                return;
            }
            if (p.action() == ChatActionPayload.REGENERATE) regenerate(sp, c);
            else if (p.action() == ChatActionPayload.DELETE_LAST) deleteLast(sp, c);
        });
    }

    private static void trimTrailingNotices(List<ChatLine> h) {
        while (!h.isEmpty()) {
            int role = h.get(h.size() - 1).role();
            if (role == ChatLine.PLAYER || role == ChatLine.COMPANION) break;
            h.remove(h.size() - 1);
        }
    }

    private static void deleteLast(ServerPlayer sp, CompanionEntity c) {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        List<ChatLine> h = c.history(sp.getUUID());
        trimTrailingNotices(h);
        if (!h.isEmpty()) h.remove(h.size() - 1);
        PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(c.getId(), List.copyOf(h), false));
    }

    private static void regenerate(ServerPlayer sp, CompanionEntity c) {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        List<ChatLine> h = c.history(sp.getUUID());
        trimTrailingNotices(h);
        if (!h.isEmpty() && h.get(h.size() - 1).role() == ChatLine.COMPANION) {
            h.remove(h.size() - 1);
        }
        boolean hasPlayer = h.stream().anyMatch(l -> l.role() == ChatLine.PLAYER);
        if (!hasPlayer) {
            PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(c.getId(), List.copyOf(h), false));
            return;
        }
        c.wake();
        PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(c.getId(), List.copyOf(h), true));
        generateReply(sp, c);
    }
    /** "@имя сообщение" в игровом чате: видят только автор и персонаж. */
    public static void handleMention(ServerChatEvent e)
    {
        String raw = e.getRawText().trim();
        if (raw.length() < 2 || raw.charAt(0) != '@') return;
        ServerPlayer sp = e.getPlayer();
        MinecraftServer server = sp.server;
        String rest = raw.substring(1);

        CompanionEntity best = null;
        int bestLen = 0;
        double bestDist = Double.MAX_VALUE;
        for (ServerLevel level : server.getAllLevels())
        {
            for (CompanionEntity c : level.getEntities(STCraft.COMPANION.get(), x -> x.isAlive() && !x.getAvatar().isEmpty()))
            {
                int len = nameLength(rest, c.getName().getString());
                if (len == 0) continue;
                double dist = level == sp.level() ? c.distanceToSqr(sp) : Double.MAX_VALUE;
                if (len > bestLen || (len == bestLen && dist < bestDist)) { best = c; bestLen = len; bestDist = dist; }
            }
        }

        if (best == null)
        {
            String word = rest.split("[\\s,:]+", 2)[0];
            if (server.getPlayerList().getPlayerByName(word) != null) return; // обращение к игроку: обычный чат
            e.setCanceled(true); // не показываем всем то, что писали персонажу
            sp.sendSystemMessage(Component.translatable("stcraft.chat.mention_unknown", word).withStyle(ChatFormatting.RED));
            return;
        }

        e.setCanceled(true);
        CompanionEntity c = best;
        double dist = bestDist;
        String text = rest.substring(bestLen).replaceFirst("^[\\s,:!]+", "").trim();
        server.execute(() -> {
            sp.sendSystemMessage(Component.translatable("stcraft.chat.mention_sent", c.getName(), text).withStyle(ChatFormatting.GRAY));
            if (text.isEmpty()) return;
            if (dist > Tuning.MENTION_RANGE * Tuning.MENTION_RANGE) reject(sp, c.getId(), "stcraft.chat.too_far");
            else send(sp, c, text);
        });
    }

    /** Сколько символов начала строки занимает имя (полное или первое слово). 0: не он. */
    private static int nameLength(String text, String name)
    {
        for (String n : new String[]{name, name.split(" ", 2)[0]})
        {
            if (!n.isEmpty() && text.regionMatches(true, 0, n, 0, n.length())
                    && (text.length() == n.length() || !Character.isLetterOrDigit(text.charAt(n.length())))) return n.length();
        }
        return 0;
    }

    private static void send(ServerPlayer sp, CompanionEntity c, String text)
    {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        c.wake();

        UUID id = sp.getUUID();
        c.addHistory(id, new ChatLine(ChatLine.PLAYER, text));

        if (!c.isStaying() && c.relation(id) != Relation.HOSTILE && STOP.matcher(text).find())
        {
            c.stay();
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying",
                    List.of(c.getName().getString())));
        }
        else if (!c.isFree() && RELEASE.matcher(text).find())
        {
            c.release();
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free",
                    List.of(c.getName().getString())));
        }
        generateReply(sp, c);
    }

    private static void generateReply(ServerPlayer sp, CompanionEntity c)
    {
        UUID id = sp.getUUID();
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        boolean stream = Config.STREAMING.get();

        c.setBusy(true);
        int mode = c.getMode();
        int affinity = c.getAffinity(id);

        String gear = c.describeGear();
        String world = c.describeWorld();
        String seen = c.describePlayer(sp);
        List<ChatLine> snapshot = List.copyOf(c.history(id));

        StringBuffer raw = new StringBuffer();
        MarkerFilter live = new MarkerFilter();
        Consumer<String> onDelta = stream ? d -> {
            raw.append(d);
            String safe = live.accept(d);
            if (!safe.isEmpty()) {
                sp.getServer().execute(() ->
                        PacketDistributor.sendToPlayer(sp, new ChatDeltaPayload(c.getId(), safe)));
            }
        } : null;

        load(c.getAvatar())
                .thenCompose(x -> {
                    Persona pe = PersonaService.pick(x.st(), sel, nick);
                    Lorebook.BookPlan plan = Lorebook.planBooks(x.ch(), x.st(), pe);
                    return TavernCommands.CLIENT.getWorldInfos(plan.allBooksToFetch())
                            .thenCompose(books -> TavernCommands.CLIENT.generate(
                                    buildMessages(x.ch(), x.st(), pe, snapshot, mode, gear, world, seen, affinity, plan, books),
                                    x.ch().name(), pe.name(), x.st(), stream, onDelta));
                })
                .whenComplete((reply, err) -> sp.getServer().execute(() -> {
                    c.setBusy(false);
                    MarkerFilter f = new MarkerFilter();
                    String out = ((f.accept(err == null ? reply : raw.toString())) + f.finish()).trim();
                    com.murong.stcraft.STCraft.LOGGER.info("Reply raw: {}", err == null ? reply : raw.toString());
                    if (!out.isEmpty())
                    {
                        c.addHistory(id, new ChatLine(ChatLine.COMPANION, out));
                        tell(sp, c, new ChatLine(ChatLine.COMPANION, out));
                    }
                    if (err != null) tell(sp, c, errorLine(err));
                    else if (out.isEmpty() && f.marker() == null) {
                        tell(sp, c, new ChatLine(ChatLine.ERROR, "stcraft.chat.empty_reply"));
                    }
                    for (String m : f.markers()) applyMarker(sp, c, m);
                }));
    }

    public static void handleState(ChatStatePayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer sp
                    && sp.level().getEntity(p.entityId()) instanceof CompanionEntity c
                    && c.distanceToSqr(sp) <= Tuning.CHAT_RANGE * Tuning.CHAT_RANGE) {
                c.setTalking(p.open());
            }
        });
    }

    private static void applyMarker(ServerPlayer sp, CompanionEntity c, String marker) {
        if (marker == null) return;
        List<String> name = List.of(c.getName().getString());
        if (marker.equals("[LIKE]") || marker.equals("[DISLIKE]")) {
            c.chatReaction(sp, marker.equals("[LIKE]"));
            return;
        }
        if (!c.relation(sp.getUUID()).allows(marker)) {
            sp.displayClientMessage(Component.translatable("stcraft.relation.refused", c.getName()), true);
            return;
        }
        if (marker.equals("[FOLLOW]")) {
            if (!(c.isFollowing() && sp.getUUID().equals(c.getFollowTarget()))) {
                c.follow(sp.getUUID());
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_following", name));
            }
        }
        else if (marker.equals("[STAY]"))
        {
            if (!c.isStaying()) {
                c.stay();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying", name));
            }
        }
        else if (marker.equals("[FREE]"))
        {
            if (!c.isFree()) {
                c.release();
                note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free", name));
            }
        }
        else if (marker.equals("[HOME]"))
        {
            c.setHome(c.blockPosition());
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.home_set", name));
        }
        else if (marker.regionMatches(true, 0, "[GIVE:", 0, 6))
        {
            giveFromMarker(sp, c, marker.substring(6, marker.length() - 1).trim());
        }
        else if (marker.equals("[GOHOME]"))
        {
            c.goHome();
            note(sp, c, new ChatLine(ChatLine.SYSTEM, "stcraft.chat.going_home", name));
        }
    }

    /** [GIVE:id], [GIVE:id:N], [GIVE:id:all]. Без количества отдаётся всё, что есть. */
    private static void giveFromMarker(ServerPlayer sp, CompanionEntity c, String body)
    {
        int count = Integer.MAX_VALUE;
        int cut = body.lastIndexOf(':');
        if (cut > 0)
        {
            String tail = body.substring(cut + 1).trim();
            if (GIVE_TAIL.matcher(tail).matches())
            {
                body = body.substring(0, cut).trim();
                if (Character.isDigit(tail.charAt(0)))
                {
                    try { count = Integer.parseInt(tail); }
                    catch (NumberFormatException e) { count = Integer.MAX_VALUE; }
                }
            }
        }
        if (count <= 0) return;
        c.giveItem(sp, body, count);
    }

    private static ChatLine errorLine(Throwable t)
    {
        TavernException te = TavernException.of(t);
        return new ChatLine(ChatLine.ERROR, te.key(), te.args());
    }

    private static JsonArray buildMessages(
            TavernCharacter ch,
            TavernClient.Settings st,
            Persona pe,
            List<ChatLine> history,
            int mode,
            String gear,
            String world,
            String seen,
            int affinity,
            Lorebook.BookPlan plan,
            Map<String, List<Lorebook.Entry>> books
    ) {
        String user = pe.name();
        List<ChatLine> talk = history.stream()
                .filter(l -> l.role() == ChatLine.PLAYER || l.role() == ChatLine.COMPANION)
                .toList();
        List<ChatLine> recentTalk = talk.subList(Math.max(0, talk.size() - Tuning.PROMPT_HISTORY), talk.size());

        Lorebook.Result lore = Lorebook.evaluate(ch, st, pe, talk, plan, books);

        JsonArray arr = new JsonArray();
        if (!lore.before().isBlank()) arr.add(msg("system", lore.before()));

        String main = mac(st.mainPrompt(ch.systemPrompt()), ch.name(), user);
        if (!main.isBlank()) arr.add(msg("system", main));

        if (!lore.after().isBlank()) arr.add(msg("system", lore.after()));

        StringBuilder card = new StringBuilder();
        if (!ch.description().isBlank()) card.append(ch.description()).append('\n');
        if (!ch.personality().isBlank()) card.append("{{char}}'s personality: ").append(ch.personality()).append('\n');
        if (!ch.scenario().isBlank()) card.append("Scenario: ").append(ch.scenario()).append('\n');
        if (!pe.description().isBlank()) card.append(pe.description()).append('\n');
        if (!card.isEmpty()) arr.add(msg("system", mac(card.toString().trim(), ch.name(), user)));

        String nsfw = mac(st.nsfwPrompt(), ch.name(), user);
        if (!nsfw.isBlank()) arr.add(msg("system", nsfw));

        arr.add(msg("system", mac(Tuning.CHAT_HINT, ch.name(), user)));
        String state = switch (mode) {
            case CompanionEntity.FOLLOW -> Tuning.STATE_FOLLOWING;
            case CompanionEntity.STAY -> Tuning.STATE_STAYING;
            default -> Tuning.STATE_FREE;
        };
        arr.add(msg("system", mac(Tuning.MARKER_HINT + " " + state + " Your gear: " + gear + ". Surroundings: " + world + ". " + seen + " Mention the surroundings and what {{user}} wears only when it is relevant.", ch.name(), user)));
        arr.add(msg("system", mac(Relation.of(affinity).prompt + " (Your relationship with {{user}} is " + affinity
                + " on a scale from -10 to 10.) " + Tuning.REACTION_HINT, ch.name(), user)));

        appendExampleDialogues(arr, ch, st, user, lore);

        String newChat = mac(st.newChatPrompt(), ch.name(), user);
        if (!newChat.isBlank()) arr.add(msg("system", newChat));

        // Собираем глубинные вставки (World Info @Depth + Author's Note WI + Character's Note depth_prompt)
        List<Lorebook.DepthInjection> injections = new ArrayList<>(lore.depthInjections());
        if (!ch.depthPrompt().isBlank()) {
            injections.add(new Lorebook.DepthInjection(
                    Math.max(0, ch.depthPromptDepth()),
                    normalizeRole(ch.depthPromptRole()),
                    100,
                    mac(ch.depthPrompt().trim(), ch.name(), user)));
        }

        Map<Integer, List<Lorebook.DepthInjection>> byIndex = new HashMap<>();
        for (Lorebook.DepthInjection inj : injections) {
            if (inj.content().isBlank()) continue;
            int idx = Math.max(0, recentTalk.size() - Math.max(0, inj.depth()));
            byIndex.computeIfAbsent(idx, k -> new ArrayList<>()).add(inj);
        }
        Comparator<Lorebook.DepthInjection> injOrder = Comparator
                .comparingInt(Lorebook.DepthInjection::depth).reversed()
                .thenComparingInt(Lorebook.DepthInjection::order);

        for (int i = 0; i <= recentTalk.size(); i++) {
            List<Lorebook.DepthInjection> atHere = byIndex.get(i);
            if (atHere != null) {
                atHere.sort(injOrder);
                for (Lorebook.DepthInjection inj : atHere) {
                    arr.add(msg(inj.role(), inj.content()));
                }
            }
            if (i < recentTalk.size()) {
                ChatLine l = recentTalk.get(i);
                arr.add(msg(l.role() == ChatLine.PLAYER ? "user" : "assistant", l.text()));
            }
        }

        String phi = mac(st.postHistoryInstructions(ch.postHistoryInstructions()), ch.name(), user);
        if (!phi.isBlank()) arr.add(msg("system", phi));

        return arr;
    }

    /** Разбирает mes_example (и блоки EMTop/EMBottom из Lorebook) на сообщения с name: example_user / example_assistant. */
    private static void appendExampleDialogues(
            JsonArray arr,
            TavernCharacter ch,
            TavernClient.Settings st,
            String userName,
            Lorebook.Result lore
    ) {
        List<String> sources = new ArrayList<>();
        sources.addAll(lore.emTop());
        if (!ch.mesExample().isBlank()) sources.add(ch.mesExample());
        sources.addAll(lore.emBottom());
        if (sources.isEmpty()) return;

        String charName = ch.name();
        String userPrefix = userName + ":";
        String charPrefix = charName + ":";
        String exampleHeader = mac(st.newExampleChatPrompt(), charName, userName);

        for (String src : sources) {
            String formatted = mac(src, charName, userName).replace("\r", "").trim();
            if (formatted.isEmpty() || formatted.equalsIgnoreCase("<START>")) continue;

            for (String rawBlock : EXAMPLE_SPLIT.split(formatted)) {
                String block = rawBlock.trim();
                if (block.isEmpty()) continue;

                List<JsonObject> parsed = new ArrayList<>();
                StringBuilder current = new StringBuilder();
                String currentSysName = null;
                StringBuilder leading = new StringBuilder();

                for (String line : block.split("\n")) {
                    if (startsWithPrefix(line, userPrefix)) {
                        if (currentSysName != null) {
                            flushExampleTurn(parsed, currentSysName, current);
                        }
                        currentSysName = "example_user";
                        current.append(line.substring(userPrefix.length()).trim());
                    } else if (startsWithPrefix(line, charPrefix)) {
                        if (currentSysName != null) {
                            flushExampleTurn(parsed, currentSysName, current);
                        }
                        currentSysName = "example_assistant";
                        current.append(line.substring(charPrefix.length()).trim());
                    } else if (currentSysName != null) {
                        current.append('\n').append(line);
                    } else {
                        if (!leading.isEmpty()) leading.append('\n');
                        leading.append(line);
                    }
                }
                if (currentSysName != null) {
                    flushExampleTurn(parsed, currentSysName, current);
                }

                if (parsed.isEmpty() && !leading.isEmpty()) {
                    // Свободный формат примеров без префиксов "Имя:"
                    parsed.add(namedMsg("system", "example_assistant", leading.toString().trim()));
                } else if (!leading.isEmpty() && !leading.toString().isBlank()) {
                    parsed.add(0, namedMsg("system", "example_assistant", leading.toString().trim()));
                }

                if (!parsed.isEmpty()) {
                    if (!exampleHeader.isBlank()) arr.add(msg("system", exampleHeader));
                    for (JsonObject m : parsed) arr.add(m);
                }
            }
        }
    }

    private static boolean startsWithPrefix(String line, String prefix)
    {
        return line.length() >= prefix.length() && line.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static void flushExampleTurn(List<JsonObject> out, String sysName, StringBuilder buf)
    {
        String text = buf.toString().trim();
        buf.setLength(0);
        if (!text.isEmpty()) out.add(namedMsg("system", sysName, text));
    }

    private static String normalizeRole(String role)
    {
        if ("user".equalsIgnoreCase(role)) return "user";
        if ("assistant".equalsIgnoreCase(role)) return "assistant";
        return "system";
    }

    private static JsonObject msg(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content);
        return o;
    }

    private static JsonObject namedMsg(String role, String name, String content) {
        JsonObject o = msg(role, content);
        o.addProperty("name", name);
        return o;
    }

    private static String mac(String s, String ch, String user) {
        if (s == null || s.isEmpty()) return "";
        return s.replace("{{char}}", ch).replace("{{user}}", user)
                .replace("{{CHAR}}", ch).replace("{{USER}}", user)
                .replace("<BOT>", ch).replace("<USER>", user);
    }

    private static void tell(ServerPlayer sp, CompanionEntity c, ChatLine line) {
        PacketDistributor.sendToPlayer(sp, new ChatReplyPayload(c.getId(), line));
    }
}