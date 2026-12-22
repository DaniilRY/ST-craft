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

    private record Session(
            TavernCharacter ch,
            TavernClient.Settings st,
            Persona pe,
            TavernChat chat,
            boolean clearLegacy
    ) {}

    private record GenResult(
            Session session,
            String rawReply,
            boolean skippedNoPlayer,
            Throwable genError
    ) {}

    private static CompletableFuture<Ctx> load(String avatar)
    {
        TavernClient t = TavernCommands.CLIENT;
        return t.getSettings().thenCompose(st -> t.getCharacter(avatar).thenApply(ch -> new Ctx(ch, st)));
    }

    /** Загружает карточку, настройки и .jsonl-чат из SillyTavern; при первом открытии мигрирует старый NBT или добавляет first_mes. */
    private static CompletableFuture<Session> loadSession(
            String avatar,
            String fileName,
            String selPersona,
            String nick,
            List<ChatLine> legacy
    ) {
        TavernClient t = TavernCommands.CLIENT;
        return load(avatar).thenCompose(ctx -> {
            Persona pe = PersonaService.pick(ctx.st(), selPersona, nick);
            return t.getChat(ctx.ch().avatar(), ctx.ch().name(), fileName).thenCompose(chat -> {
                if (chat.isEmpty()) {
                    if (!legacy.isEmpty()) {
                        for (ChatLine l : legacy) {
                            if (l.role() == ChatLine.PLAYER) {
                                chat.appendUser(pe, l.text());
                            } else if (l.role() == ChatLine.COMPANION) {
                                chat.appendCompanion(ctx.ch().name(), l.text(), ctx.st().source(), ctx.st().model());
                            } else if (l.role() == ChatLine.SYSTEM || l.role() == ChatLine.INFO) {
                                chat.appendNotice(l);
                            }
                        }
                        if (!chat.isEmpty()) {
                            return t.saveChat(ctx.ch(), fileName, chat)
                                    .thenApply(v -> new Session(ctx.ch(), ctx.st(), pe, chat, true));
                        }
                    }
                    if (!ctx.ch().firstMes().isBlank()) {
                        chat.appendCompanion(ctx.ch().name(),
                                mac(ctx.ch().firstMes(), ctx.ch().name(), pe.name()), "", "");
                        return t.saveChat(ctx.ch(), fileName, chat)
                                .thenApply(v -> new Session(ctx.ch(), ctx.st(), pe, chat, !legacy.isEmpty()));
                    }
                    return CompletableFuture.completedFuture(
                            new Session(ctx.ch(), ctx.st(), pe, chat, !legacy.isEmpty()));
                }
                return t.ensureActiveChat(ctx.ch(), fileName)
                        .thenApply(v -> new Session(ctx.ch(), ctx.st(), pe, chat, !legacy.isEmpty()));
            });
        });
    }

    private static void note(ServerPlayer sp, CompanionEntity c, ChatLine line)
    {
        tell(sp, c, line);
    }

    public static void open(ServerPlayer sp, CompanionEntity c)
    {
        c.wake();
        UUID id = sp.getUUID();
        String fileName = c.getOrCreateChatFile(sp);
        List<ChatLine> legacy = c.peekLegacyHistory(id);
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        loadSession(c.getAvatar(), fileName, sel, nick, legacy).whenComplete((s, err) -> sp.getServer().execute(() -> {
            if (err == null) {
                if (s.clearLegacy()) c.clearLegacyHistory(id);
                List<ChatLine> recent = s.chat().recentChatLines(Config.HISTORY_MAX.get());
                PacketDistributor.sendToPlayer(sp,
                        new OpenChatPayload(c.getId(), c.getName().getString(), s.pe().name(), recent));
            } else {
                List<ChatLine> fallback = legacy.size() <= Config.HISTORY_MAX.get()
                        ? legacy
                        : List.copyOf(legacy.subList(legacy.size() - Config.HISTORY_MAX.get(), legacy.size()));
                PacketDistributor.sendToPlayer(sp,
                        new OpenChatPayload(c.getId(), c.getName().getString(), nick, fallback));
                tell(sp, c, errorLine(err));
            }
            PacketDistributor.sendToPlayer(sp, new AffinityPayload(c.getId(), c.getAffinity(id)));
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

    private static void deleteLast(ServerPlayer sp, CompanionEntity c) {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        c.setBusy(true);
        UUID id = sp.getUUID();
        String fileName = c.getOrCreateChatFile(sp);
        List<ChatLine> legacy = c.peekLegacyHistory(id);
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();

        loadSession(c.getAvatar(), fileName, sel, nick, legacy)
                .thenCompose(s -> {
                    boolean removed = s.chat().removeLastDialogueMessage();
                    CompletableFuture<Void> save = removed
                            ? TavernCommands.CLIENT.saveChat(s.ch(), fileName, s.chat())
                            : CompletableFuture.completedFuture(null);
                    return save.thenApply(v -> s);
                })
                .whenComplete((s, err) -> sp.getServer().execute(() -> {
                    c.setBusy(false);
                    if (err == null) {
                        if (s.clearLegacy()) c.clearLegacyHistory(id);
                        PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(
                                c.getId(), s.chat().recentChatLines(Config.HISTORY_MAX.get()), false));
                    } else {
                        tell(sp, c, errorLine(err));
                    }
                }));
    }

    private static void regenerate(ServerPlayer sp, CompanionEntity c) {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        c.wake();
        runTurn(sp, c, null, null, true);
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
        ChatLine immediateNotice = null;
        if (!c.isStaying() && c.relation(id) != Relation.HOSTILE && STOP.matcher(text).find())
        {
            c.stay();
            immediateNotice = new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying",
                    List.of(c.getName().getString()));
            tell(sp, c, immediateNotice);
        }
        else if (!c.isFree() && RELEASE.matcher(text).find())
        {
            c.release();
            immediateNotice = new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free",
                    List.of(c.getName().getString()));
            tell(sp, c, immediateNotice);
        }
        runTurn(sp, c, text, immediateNotice, false);
    }

    private static void runTurn(
            ServerPlayer sp,
            CompanionEntity c,
            String newPlayerText,
            ChatLine playerNotice,
            boolean isRegenerate
    ) {
        UUID id = sp.getUUID();
        String fileName = c.getOrCreateChatFile(sp);
        List<ChatLine> legacy = c.peekLegacyHistory(id);
        String sel = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        boolean stream = Config.STREAMING.get();

        c.setBusy(true);
        int mode = c.getMode();
        int affinity = c.getAffinity(id);

        String gear = c.describeGear();
        String world = c.describeWorld();
        String seen = c.describePlayer(sp);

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

        loadSession(c.getAvatar(), fileName, sel, nick, legacy)
                .thenCompose(s -> {
                    if (newPlayerText != null) {
                        s.chat().appendUser(s.pe(), newPlayerText);
                        if (playerNotice != null) s.chat().appendNotice(playerNotice);
                        return TavernCommands.CLIENT.saveChat(s.ch(), fileName, s.chat()).thenApply(v -> s);
                    }
                    if (isRegenerate && s.chat().removeTrailingCompanionMessage()) {
                        return TavernCommands.CLIENT.saveChat(s.ch(), fileName, s.chat()).thenApply(v -> s);
                    }
                    return CompletableFuture.completedFuture(s);
                })
                .thenCompose(s -> {
                    if (isRegenerate) {
                        boolean hasPlayer = s.chat().hasPlayerMessage();
                        List<ChatLine> recent = s.chat().recentChatLines(Config.HISTORY_MAX.get());
                        sp.getServer().execute(() -> PacketDistributor.sendToPlayer(
                                sp, new ChatHistoryPayload(c.getId(), recent, hasPlayer)));
                        if (!hasPlayer) {
                            return CompletableFuture.completedFuture(new GenResult(s, "", true, null));
                        }
                    }

                    List<ChatLine> fullHistory = s.chat().toChatLines();
                    Lorebook.BookPlan plan = Lorebook.planBooks(s.ch(), s.st(), s.pe());
                    return TavernCommands.CLIENT.getWorldInfos(plan.allBooksToFetch())
                            .thenCompose(books -> TavernCommands.CLIENT.generate(
                                    buildMessages(s.ch(), s.st(), s.pe(), fullHistory, mode, gear, world, seen, affinity, plan, books),
                                    s.ch().name(), s.pe().name(), s.st(), stream, onDelta))
                            .handle((reply, genErr) -> new GenResult(s, reply, false, genErr));
                })
                .whenComplete((res, loadErr) -> sp.getServer().execute(() -> {
                    if (res != null && res.session().clearLegacy()) {
                        c.clearLegacyHistory(id);
                    }
                    if (loadErr != null) {
                        c.setBusy(false);
                        tell(sp, c, errorLine(loadErr));
                        return;
                    }
                    if (res.skippedNoPlayer()) {
                        c.setBusy(false);
                        return;
                    }

                    Session s = res.session();
                    Throwable genErr = res.genError();
                    MarkerFilter f = new MarkerFilter();
                    String textSrc = genErr == null ? res.rawReply() : raw.toString();
                    String out = (f.accept(textSrc == null ? "" : textSrc) + f.finish()).trim();
                    STCraft.LOGGER.info("Reply raw: {}", textSrc);

                    if (!out.isEmpty()) {
                        s.chat().appendCompanion(s.ch().name(), out, s.st().source(), s.st().model());
                        tell(sp, c, new ChatLine(ChatLine.COMPANION, out));
                    }
                    if (genErr != null) {
                        tell(sp, c, errorLine(genErr));
                    } else if (out.isEmpty() && f.marker() == null) {
                        tell(sp, c, new ChatLine(ChatLine.ERROR, "stcraft.chat.empty_reply"));
                    }

                    List<ChatLine> markerNotices = new ArrayList<>();
                    for (String m : f.markers()) {
                        ChatLine notice = applyMarker(sp, c, m);
                        if (notice != null) {
                            s.chat().appendNotice(notice);
                            markerNotices.add(notice);
                            tell(sp, c, notice);
                        }
                    }

                    // Если ответ состоял только из маркера без текста — сбрасываем индикатор ожидания на клиенте
                    if (out.isEmpty() && genErr == null && f.marker() != null) {
                        PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(
                                c.getId(), s.chat().recentChatLines(Config.HISTORY_MAX.get()), false));
                    }

                    if (!out.isEmpty() || !markerNotices.isEmpty()) {
                        TavernCommands.CLIENT.saveChat(s.ch(), fileName, s.chat())
                                .whenComplete((v, saveErr) -> {
                                    if (saveErr != null) {
                                        STCraft.LOGGER.warn("Failed to save companion reply to Tavern chat '{}': {}",
                                                fileName, saveErr.toString());
                                    }
                                    sp.getServer().execute(() -> c.setBusy(false));
                                });
                    } else {
                        c.setBusy(false);
                    }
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

    private static ChatLine applyMarker(ServerPlayer sp, CompanionEntity c, String marker) {
        if (marker == null) return null;
        List<String> name = List.of(c.getName().getString());
        if (marker.equals("[LIKE]") || marker.equals("[DISLIKE]")) {
            c.chatReaction(sp, marker.equals("[LIKE]"));
            return null;
        }
        if (!c.relation(sp.getUUID()).allows(marker)) {
            sp.displayClientMessage(Component.translatable("stcraft.relation.refused", c.getName()), true);
            return null;
        }
        if (marker.equals("[FOLLOW]")) {
            if (!(c.isFollowing() && sp.getUUID().equals(c.getFollowTarget()))) {
                c.follow(sp.getUUID());
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_following", name);
            }
        }
        else if (marker.equals("[STAY]"))
        {
            if (!c.isStaying()) {
                c.stay();
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying", name);
            }
        }
        else if (marker.equals("[FREE]"))
        {
            if (!c.isFree()) {
                c.release();
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free", name);
            }
        }
        else if (marker.equals("[HOME]"))
        {
            c.setHome(c.blockPosition());
            return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.home_set", name);
        }
        else if (marker.regionMatches(true, 0, "[GIVE:", 0, 6))
        {
            giveFromMarker(sp, c, marker.substring(6, marker.length() - 1).trim());
        }
        else if (marker.equals("[GOHOME]"))
        {
            c.goHome();
            return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.going_home", name);
        }
        return null;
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
        int promptMax = Config.PROMPT_HISTORY.get();
        List<ChatLine> recentTalk = talk.subList(Math.max(0, talk.size() - promptMax), talk.size());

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