package com.murong.stcraft.tavern;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.entity.AffinityRules;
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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ChatService
{
    private ChatService() {}

    private static final Pattern STOP = Pattern.compile("(?iu)(?<!\\p{L})(стой|стоять|останься|оставайся|жди|подожди|ждать|stay|stop|wait)(?!\\p{L})");
    private static final Pattern RELEASE = Pattern.compile("(?iu)(?<!\\p{L})(свободен|свободна|гуляй|иди гулять|можешь гулять|you are free|you're free)(?!\\p{L})");
    private static final Pattern GIVE_TAIL = Pattern.compile("(?iu)^(\\d+|all|\\*)$");
    private static final Pattern AFFINITY_VALUE = Pattern.compile("([+\\-−–—]?\\s*\\d+)");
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

    private record SaveOutcome(TavernChat chat, boolean webEdited) {}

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
                if (!chat.existsOnServer() && chat.isEmpty()) {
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
            int maxHistory = Tuning.historyMax();
            if (err == null) {
                if (s.clearLegacy()) c.clearLegacyHistory(id);
                List<ChatLine> recent = s.chat().recentChatLines(maxHistory);
                PacketDistributor.sendToPlayer(sp,
                        new OpenChatPayload(c.getId(), c.getName().getString(), s.pe().name(), recent));
            } else {
                List<ChatLine> fallback = legacy.size() <= maxHistory
                        ? legacy
                        : List.copyOf(legacy.subList(legacy.size() - maxHistory, legacy.size()));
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
            if (text.isEmpty() || text.length() > Tuning.chatInputMax()) return;
            double range = Tuning.chatRange();
            if (!(sp.level().getEntity(p.entityId()) instanceof CompanionEntity c)
                    || c.distanceToSqr(sp) > range * range) {
                reject(sp, p.entityId(), "stcraft.chat.too_far");
                return;
            }
            send(sp, c, text);
        });
    }

    public static void handleAction(ChatActionPayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            double range = Tuning.chatRange();
            if (!(sp.level().getEntity(p.entityId()) instanceof CompanionEntity c)
                    || c.distanceToSqr(sp) > range * range) {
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
                                c.getId(), s.chat().recentChatLines(Tuning.historyMax()), false));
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
    /** Упоминание "@имя" в любой части сообщения обычного игрового чата: видят только автор и персонаж. */
    public static void handleMention(ServerChatEvent e)
    {
        String raw = e.getRawText().trim();
        if (raw.length() < 2 || raw.indexOf('@') < 0) return;
        ServerPlayer sp = e.getPlayer();
        MinecraftServer server = sp.server;

        List<MentionParser.Candidate<CompanionEntity>> candidates = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            boolean sameLevel = level == sp.level();
            for (CompanionEntity c : level.getEntities(STCraft.COMPANION.get(),
                    x -> x.isAlive() && !x.isDeadOrDying() && !x.getAvatar().isEmpty())) {
                double dist = sameLevel ? c.distanceToSqr(sp) : Double.MAX_VALUE;
                candidates.add(new MentionParser.Candidate<>(
                        c.getAvatar(), c.getName().getString(), sameLevel, dist, c));
            }
        }

        MentionParser.Parsed<CompanionEntity> parsed = MentionParser.parse(raw, candidates);
        if (!parsed.hasMentions()) {
            if (parsed.unknownTokens().isEmpty()) return;
            for (String word : parsed.unknownTokens()) {
                if (server.getPlayerList().getPlayerByName(word) != null) return; // обращение к игроку: обычный чат
            }
            e.setCanceled(true); // не показываем всем то, что писали персонажу
            sp.sendSystemMessage(Component.translatable("stcraft.chat.mention_unknown",
                    parsed.unknownTokens().get(0)).withStyle(ChatFormatting.RED));
            return;
        }

        e.setCanceled(true);
        MentionParser.Candidate<CompanionEntity> first = parsed.mentions().get(0);
        CompanionEntity c = first.value();
        double dist = first.distanceSqr();
        String text = MentionParser.stripLeadingSingleAddress(raw, parsed);
        boolean hasText = parsed.hasMessageContent();
        String speakerName = PersonaService.displayName(sp);
        server.execute(() -> {
            sp.sendSystemMessage(ChatFormat.speaker(speakerName, ChatFormatting.GOLD,
                    parsed.formatHighlighted(ChatFormatting.WHITE, ChatFormatting.AQUA)));
            if (!hasText || text.isEmpty()) return;
            if (dist > Tuning.mentionRange() * Tuning.mentionRange()) reject(sp, c.getId(), "stcraft.chat.too_far");
            else send(sp, c, text);
        });
    }

    private static void send(ServerPlayer sp, CompanionEntity c, String text)
    {
        if (c.isBusy()) {
            reject(sp, c.getId(), "stcraft.chat.busy");
            return;
        }
        if (!c.isFollowingOther(sp)) c.wake();

        UUID id = sp.getUUID();
        ChatLine immediateNotice = null;
        if (c.canControlMovement(sp)) {
            if (!c.isStaying() && c.relation(id) != Relation.HOSTILE && STOP.matcher(text).find())
            {
                c.stay();
                immediateNotice = new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying",
                        List.of(c.getName().getString()));
                tell(sp, c, immediateNotice);
            }
            else if (!c.isFree() && c.relation(id) != Relation.HOSTILE && RELEASE.matcher(text).find())
            {
                c.release();
                immediateNotice = new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free",
                        List.of(c.getName().getString()));
                tell(sp, c, immediateNotice);
            }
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
        boolean stream = Tuning.streaming();

        c.setBusy(true);
        int mode = c.getMode();
        boolean followingOther = c.isFollowingOther(sp);
        String leaderName = followingOther ? c.resolveFollowName(sp.server) : "";
        int affinity = c.getAffinity(id);

        String health = c.describeHealth();
        String gear = c.describeGear();
        String world = c.describeWorld();
        String nearby = c.describeNearby();
        String seen = c.describePlayer(sp);
        String combat = c.describeCombat();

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

        try {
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
                            List<ChatLine> recent = s.chat().recentChatLines(Tuning.historyMax());
                            sp.getServer().execute(() -> PacketDistributor.sendToPlayer(
                                    sp, new ChatHistoryPayload(c.getId(), recent, hasPlayer)));
                            if (!hasPlayer) {
                                return CompletableFuture.completedFuture(new GenResult(s, "", true, null));
                            }
                        }

                        List<ChatLine> fullHistory = s.chat().toChatLines();
                        TavernChat.AuthorNote authorNote = s.chat().authorNote();
                        Lorebook.BookPlan plan = Lorebook.planBooks(s.ch(), s.st(), s.pe());
                        return TavernCommands.CLIENT.getWorldInfos(plan.allBooksToFetch())
                                .thenCompose(books -> TavernCommands.CLIENT.generate(
                                        buildMessages(s.ch(), s.st(), s.pe(), fullHistory, authorNote, mode, followingOther,
                                                leaderName, health, gear, world, nearby, seen, combat, affinity, plan, books),
                                        s.ch().name(), s.pe().name(), s.st(), stream, onDelta))
                                .handle((reply, genErr) -> new GenResult(s, reply, false, genErr));
                    })
                    .whenComplete((res, loadErr) -> sp.getServer().execute(() -> {
                        boolean asyncSaving = false;
                        try {
                            if (res != null && res.session().clearLegacy()) {
                                c.clearLegacyHistory(id);
                            }
                            if (loadErr != null) {
                                tell(sp, c, errorLine(loadErr));
                                return;
                            }
                            if (res.skippedNoPlayer()) {
                                return;
                            }

                            Session s = res.session();
                            List<ChatLine> beforeGenLines = s.chat().toChatLines();
                            Throwable genErr = res.genError();
                            MarkerFilter f = new MarkerFilter();
                            String textSrc = genErr == null ? res.rawReply() : raw.toString();
                            String out = (f.accept(textSrc == null ? "" : textSrc) + f.finish()).trim();
                            STCraft.LOGGER.info("Reply raw: {}", textSrc);

                            if (!out.isEmpty()) {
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
                                    markerNotices.add(notice);
                                    tell(sp, c, notice);
                                }
                            }

                            boolean markerOnly = out.isEmpty() && genErr == null && f.marker() != null;
                            if (!out.isEmpty() || !markerNotices.isEmpty()) {
                                asyncSaving = true;
                                appendReplyAndSave(s.ch(), fileName, out, s.st().source(), s.st().model(),
                                        markerNotices, s.chat(), beforeGenLines, true)
                                        .whenComplete((saved, saveErr) -> sp.getServer().execute(() -> {
                                            c.setBusy(false);
                                            if (saveErr != null) {
                                                STCraft.LOGGER.warn("Failed to save companion reply to Tavern chat '{}': {}",
                                                        fileName, saveErr.toString());
                                                tell(sp, c, errorLine(saveErr));
                                            } else if (genErr == null && (saved.webEdited() || markerOnly)) {
                                                PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(
                                                        c.getId(), saved.chat().recentChatLines(Tuning.historyMax()), false));
                                            }
                                        }));
                            } else if (markerOnly) {
                                // Ответ состоял только из маркера без текста и без системной записи: сбрасываем ожидание на клиенте
                                PacketDistributor.sendToPlayer(sp, new ChatHistoryPayload(
                                        c.getId(), s.chat().recentChatLines(Tuning.historyMax()), false));
                            }
                        } finally {
                            if (!asyncSaving) c.setBusy(false);
                        }
                    }));
        } catch (Throwable t) {
            c.setBusy(false);
            throw t;
        }
    }

    /**
     * Перечитывает актуальный .jsonl из Таверны перед дозаписью ответа модели,
     * чтобы не затереть правки, сделанные в веб-интерфейсе во время генерации.
     */
    private static CompletableFuture<SaveOutcome> appendReplyAndSave(
            TavernCharacter ch,
            String fileName,
            String replyText,
            String api,
            String model,
            List<ChatLine> notices,
            TavernChat fallbackNewChat,
            List<ChatLine> beforeGenLines,
            boolean allowRetry
    ) {
        TavernClient t = TavernCommands.CLIENT;
        return t.getChat(ch.avatar(), ch.name(), fileName)
                .thenCompose(latest -> {
                    TavernChat target = latest.existsOnServer() ? latest : fallbackNewChat.copy();
                    boolean webEdited = latest.existsOnServer() && !latest.toChatLines().equals(beforeGenLines);
                    if (!replyText.isEmpty()) {
                        target.appendCompanion(ch.name(), replyText, api, model);
                    }
                    for (ChatLine n : notices) {
                        target.appendNotice(n);
                    }
                    return t.saveChat(ch, fileName, target).thenApply(v -> new SaveOutcome(target, webEdited));
                })
                .exceptionallyCompose(err -> {
                    if (allowRetry) {
                        STCraft.LOGGER.warn("Retrying chat save after concurrent change on '{}': {}",
                                fileName, TavernException.of(err).getMessage());
                        return appendReplyAndSave(ch, fileName, replyText, api, model, notices,
                                fallbackNewChat, beforeGenLines, false);
                    }
                    return CompletableFuture.failedFuture(err);
                });
    }

    public static void handleState(ChatStatePayload p, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            double range = Tuning.chatRange();
            if (ctx.player() instanceof ServerPlayer sp
                    && sp.level().getEntity(p.entityId()) instanceof CompanionEntity c
                    && (!p.open() || c.distanceToSqr(sp) <= range * range)) {
                c.setTalking(sp.getUUID(), p.open());
            }
        });
    }

    public static ChatLine applyMarker(ServerPlayer sp, CompanionEntity c, String marker) {
        return applyMarker(sp, c, marker, true);
    }

    public static ChatLine applyMarker(ServerPlayer sp, CompanionEntity c, String marker, boolean allowGive) {
        if (marker == null) return null;
        if (marker.equalsIgnoreCase("[LIKE]") || marker.equalsIgnoreCase("[DISLIKE]")) {
            c.chatReaction(sp, marker.equalsIgnoreCase("[LIKE]"));
            return null;
        }

        if (marker.regionMatches(true, 0, "[AFFINITY:", 0, 10) && marker.length() > 11) {
            String body = marker.substring(10, marker.length() - 1).trim();
            Matcher m = AFFINITY_VALUE.matcher(body);
            if (m.find()) {
                String normalized = m.group(1)
                        .replace('−', '-')
                        .replace('–', '-')
                        .replace('—', '-')
                        .replaceAll("\\s+", "");
                try {
                    int delta = Integer.parseInt(normalized);
                    int applied = c.applyChatAffinity(sp, delta);
                    if (applied != 0) {
                        boolean major = Math.abs(applied) >= AffinityRules.LORE_SHIFT_MIN;
                        String key = applied > 0
                                ? (major ? "stcraft.chat.affinity_up" : "stcraft.chat.affinity_slight_up")
                                : (major ? "stcraft.chat.affinity_down" : "stcraft.chat.affinity_slight_down");
                        String signed = (applied > 0 ? "+" : "") + applied;
                        return new ChatLine(ChatLine.INFO, key, List.of(c.getName().getString(), signed));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            return null;
        }

        if (marker.regionMatches(true, 0, "[GIVE:", 0, 6)) {
            if (allowGive) giveFromMarker(sp, c, marker.substring(6, marker.length() - 1).trim());
            return null;
        }

        if (marker.equalsIgnoreCase("[FOLLOW]") || marker.equalsIgnoreCase("[STAY]")
                || marker.equalsIgnoreCase("[FREE]") || marker.equalsIgnoreCase("[GOHOME]")
                || marker.equalsIgnoreCase("[HOME]")) {
            if (!c.canControlMovement(sp)) {
                sp.displayClientMessage(Component.translatable("stcraft.chat.busy_following",
                        c.getName(), c.resolveFollowName(sp.server)), true);
                return null;
            }
        }

        List<String> name = List.of(c.getName().getString());
        if (marker.equalsIgnoreCase("[FOLLOW]")) {
            if (!(c.isFollowing() && sp.getUUID().equals(c.getFollowTarget()))) {
                c.follow(sp);
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_following", name);
            }
        } else if (marker.equalsIgnoreCase("[STAY]")) {
            if (!c.isStaying()) {
                c.stay();
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_staying", name);
            }
        } else if (marker.equalsIgnoreCase("[FREE]")) {
            if (!c.isFree()) {
                c.release();
                return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.now_free", name);
            }
        } else if (marker.equalsIgnoreCase("[HOME]")) {
            c.setHome(c.blockPosition());
            return new ChatLine(ChatLine.SYSTEM, "stcraft.chat.home_set", name);
        } else if (marker.equalsIgnoreCase("[GOHOME]")) {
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

    public static ChatLine errorLine(Throwable t)
    {
        TavernException te = TavernException.of(t);
        return new ChatLine(ChatLine.ERROR, te.key(), te.args());
    }

    /** Убирает дублирующий префикс "ИмяПерсонажа: " в начале ответа модели в групповом чате. */
    public static String stripLeadingCharPrefix(String text, String charName)
    {
        if (text == null || text.isEmpty() || charName == null || charName.isBlank()) return text == null ? "" : text;
        String trimmed = text.trim();
        String prefix = charName.trim() + ":";
        if (trimmed.length() > prefix.length() && trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return trimmed.substring(prefix.length()).trim();
        }
        return trimmed;
    }

    public static JsonArray buildGroupMessages(
            TavernCharacter ch,
            TavernClient.Settings st,
            Persona pe,
            List<TavernChat.GroupEntry> groupHistory,
            TavernChat.AuthorNote authorNote,
            List<String> groupMemberNames,
            boolean isRadio,
            boolean isFarFromPlayer,
            String distanceLabel,
            boolean isAutoMode,
            int mode,
            boolean followingOther,
            String leaderName,
            String health,
            String gear,
            String world,
            String nearby,
            String seen,
            String combat,
            int affinity,
            Lorebook.BookPlan plan,
            Map<String, List<Lorebook.Entry>> books
    ) {
        String user = pe.name();
        String groupJoined = String.join(", ", groupMemberNames);
        int promptMax = Tuning.promptHistory();
        List<TavernChat.GroupEntry> recent = groupHistory.subList(
                Math.max(0, groupHistory.size() - promptMax), groupHistory.size());

        List<ChatLine> loreScanLines = new ArrayList<>(groupHistory.size());
        for (TavernChat.GroupEntry ge : groupHistory) {
            boolean ownAssistant = !ge.isUser()
                    && ((!ch.avatar().isBlank() && ch.avatar().equals(ge.originalAvatar()))
                    || ch.name().equalsIgnoreCase(ge.speakerName()));
            String txt = ownAssistant || ge.isUser() ? ge.text() : (ge.speakerName() + ": " + ge.text());
            loreScanLines.add(new ChatLine(ownAssistant ? ChatLine.COMPANION : ChatLine.PLAYER, txt));
        }

        Lorebook.Result lore = Lorebook.evaluate(ch, st, pe, loreScanLines, plan, books);
        TavernClient.PresetPromptPlan presetPlan = st.customPrompts();
        boolean activeAn = authorNote != null && authorNote.isActiveForTurn(groupHistory.size());
        String anText = activeAn ? macGroup(authorNote.prompt(), ch.name(), user, groupJoined) : "";

        JsonArray arr = new JsonArray();
        if (!lore.before().isBlank()) arr.add(msg("system", lore.before()));

        String main = macGroup(st.mainPromptForGroup(ch.systemPrompt(), groupJoined), ch.name(), user, groupJoined);
        if (!main.isBlank()) arr.add(msg("system", main));

        if (!lore.after().isBlank()) arr.add(msg("system", lore.after()));

        if (activeAn && authorNote.position() == 0 && !anText.isBlank()) {
            arr.add(msg(authorNote.role(), anText));
        }

        StringBuilder card = new StringBuilder();
        if (!ch.description().isBlank()) card.append(ch.description()).append('\n');
        if (!ch.personality().isBlank()) card.append("{{char}}'s personality: ").append(ch.personality()).append('\n');
        if (!ch.scenario().isBlank()) card.append("Scenario: ").append(ch.scenario()).append('\n');
        if (!pe.description().isBlank()) card.append(pe.description()).append('\n');
        if (!card.isEmpty()) arr.add(msg("system", macGroup(card.toString().trim(), ch.name(), user, groupJoined)));

        if (activeAn && authorNote.position() == 2 && !anText.isBlank()) {
            arr.add(msg(authorNote.role(), anText));
        }

        for (TavernClient.PresetPrompt pp : presetPlan.beforeHistory()) {
            String content = macGroup(pp.content(), ch.name(), user, groupJoined);
            if (!content.isBlank()) arr.add(msg(pp.role(), content));
        }

        String nsfw = macGroup(st.nsfwPrompt(), ch.name(), user, groupJoined);
        if (!nsfw.isBlank()) arr.add(msg("system", nsfw));

        String chatHintTemplate = isRadio ? Tuning.radioChatHint() : Tuning.groupChatHint();
        arr.add(msg("system", macGroup(chatHintTemplate.formatted(groupJoined), ch.name(), user, groupJoined)));

        String state;
        if (mode == CompanionEntity.FOLLOW) {
            String leader = leaderName == null || leaderName.isBlank() ? "another player" : leaderName;
            state = followingOther ? Tuning.STATE_FOLLOWING_OTHER.formatted(leader, leader) : Tuning.STATE_FOLLOWING;
        } else if (mode == CompanionEntity.STAY) {
            state = Tuning.STATE_STAYING;
        } else {
            state = Tuning.STATE_FREE;
        }
        String nearbyPart = (nearby == null || nearby.isEmpty()) ? "" : " " + nearby;
        String combatPart = (combat == null || combat.isEmpty()) ? "" : " " + combat;
        String farPart = isFarFromPlayer
                ? " " + macGroup(Tuning.RADIO_FAR_NOTE.formatted(distanceLabel), ch.name(), user, groupJoined)
                : " " + seen;
        arr.add(msg("system", macGroup("[Game World Context — silent background reference] "
                + Tuning.MARKER_HINT + " " + state
                + " Your health: " + health + "."
                + " Your gear: " + gear + "."
                + " Surroundings: " + world + "."
                + nearbyPart + combatPart + farPart
                + " " + Tuning.WORLD_CONTEXT_NOTE, ch.name(), user, groupJoined)));
        arr.add(msg("system", macGroup(Relation.of(affinity).prompt + " (Your relationship score with {{user}} is " + affinity
                + " on a scale from " + AffinityRules.MIN + " to " + AffinityRules.MAX + ".) " + Tuning.REACTION_HINT,
                ch.name(), user, groupJoined)));

        appendExampleDialogues(arr, ch, st, user, lore);

        String newGroupChat = macGroup(st.newGroupChatPrompt(), ch.name(), user, groupJoined);
        if (!newGroupChat.isBlank()) arr.add(msg("system", newGroupChat));

        List<Lorebook.DepthInjection> injections = new ArrayList<>(lore.depthInjections());
        for (Lorebook.DepthInjection pi : presetPlan.depthInjections()) {
            String formatted = macGroup(pi.content(), ch.name(), user, groupJoined);
            if (!formatted.isBlank()) {
                injections.add(new Lorebook.DepthInjection(pi.depth(), pi.role(), pi.order(), formatted));
            }
        }
        if (activeAn && authorNote.position() == 1 && !anText.isBlank()) {
            injections.add(new Lorebook.DepthInjection(authorNote.depth(), authorNote.role(), 0, anText));
        }
        if (!ch.depthPrompt().isBlank()) {
            injections.add(new Lorebook.DepthInjection(
                    Math.max(0, ch.depthPromptDepth()),
                    normalizeRole(ch.depthPromptRole()),
                    100,
                    macGroup(ch.depthPrompt().trim(), ch.name(), user, groupJoined)));
        }

        Map<Integer, List<Lorebook.DepthInjection>> byIndex = new HashMap<>();
        for (Lorebook.DepthInjection inj : injections) {
            if (inj.content().isBlank()) continue;
            int idx = Math.max(0, recent.size() - Math.max(0, inj.depth()));
            byIndex.computeIfAbsent(idx, k -> new ArrayList<>()).add(inj);
        }
        Comparator<Lorebook.DepthInjection> injOrder = Comparator
                .comparingInt(Lorebook.DepthInjection::depth).reversed()
                .thenComparingInt(Lorebook.DepthInjection::order);

        boolean hasUserMsg = false;
        for (int i = 0; i <= recent.size(); i++) {
            List<Lorebook.DepthInjection> atHere = byIndex.get(i);
            if (atHere != null) {
                atHere.sort(injOrder);
                for (Lorebook.DepthInjection inj : atHere) {
                    if ("user".equals(inj.role())) hasUserMsg = true;
                    arr.add(msg(inj.role(), inj.content()));
                }
            }
            if (i < recent.size()) {
                TavernChat.GroupEntry ge = recent.get(i);
                boolean isOwn = !ge.isUser()
                        && ((!ch.avatar().isBlank() && ch.avatar().equals(ge.originalAvatar()))
                        || ch.name().equalsIgnoreCase(ge.speakerName()));
                if (isOwn) {
                    arr.add(msg("assistant", ge.text()));
                } else {
                    String speaker = ge.speakerName() == null || ge.speakerName().isBlank()
                            ? (ge.isUser() ? user : "Companion")
                            : ge.speakerName();
                    arr.add(msg("user", speaker + ": " + ge.text()));
                    hasUserMsg = true;
                }
            }
        }

        for (TavernClient.PresetPrompt pp : presetPlan.afterHistory()) {
            String content = macGroup(pp.content(), ch.name(), user, groupJoined);
            if (!content.isBlank()) {
                if ("user".equals(pp.role())) hasUserMsg = true;
                arr.add(msg(pp.role(), content));
            }
        }

        String phi = macGroup(st.postHistoryInstructions(ch.postHistoryInstructions()), ch.name(), user, groupJoined);
        if (!phi.isBlank()) arr.add(msg("system", phi));

        arr.add(msg("system", macGroup(Tuning.postHistoryReminder(), ch.name(), user, groupJoined)));

        String nudge = isAutoMode
                ? macGroup(Tuning.AUTO_MODE_NUDGE, ch.name(), user, groupJoined)
                : macGroup(st.groupNudgePrompt(), ch.name(), user, groupJoined);
        if (!nudge.isBlank()) arr.add(msg(hasUserMsg ? "system" : "user", nudge));

        return arr;
    }

    private static String macGroup(String s, String ch, String user, String group)
    {
        if (s == null || s.isEmpty()) return "";
        String groupTarget = (group == null || group.isBlank()) ? ch : group;
        return mac(s.replace("{{charIfNotGroup}}", groupTarget), ch, user)
                .replace("{{group}}", group).replace("{{GROUP}}", group);
    }

    private static JsonArray buildMessages(
            TavernCharacter ch,
            TavernClient.Settings st,
            Persona pe,
            List<ChatLine> history,
            TavernChat.AuthorNote authorNote,
            int mode,
            boolean followingOther,
            String leaderName,
            String health,
            String gear,
            String world,
            String nearby,
            String seen,
            String combat,
            int affinity,
            Lorebook.BookPlan plan,
            Map<String, List<Lorebook.Entry>> books
    ) {
        String user = pe.name();
        List<ChatLine> talk = history.stream()
                .filter(l -> l.role() == ChatLine.PLAYER || l.role() == ChatLine.COMPANION)
                .toList();
        int promptMax = Tuning.promptHistory();
        List<ChatLine> recentTalk = talk.subList(Math.max(0, talk.size() - promptMax), talk.size());

        Lorebook.Result lore = Lorebook.evaluate(ch, st, pe, talk, plan, books);
        TavernClient.PresetPromptPlan presetPlan = st.customPrompts();
        boolean activeAn = authorNote != null && authorNote.isActiveForTurn(talk.size());
        String anText = activeAn ? mac(authorNote.prompt(), ch.name(), user) : "";

        JsonArray arr = new JsonArray();
        if (!lore.before().isBlank()) arr.add(msg("system", lore.before()));

        String main = mac(st.mainPrompt(ch.systemPrompt()), ch.name(), user);
        if (!main.isBlank()) arr.add(msg("system", main));

        if (!lore.after().isBlank()) arr.add(msg("system", lore.after()));

        if (activeAn && authorNote.position() == 0 && !anText.isBlank()) {
            arr.add(msg(authorNote.role(), anText));
        }

        StringBuilder card = new StringBuilder();
        if (!ch.description().isBlank()) card.append(ch.description()).append('\n');
        if (!ch.personality().isBlank()) card.append("{{char}}'s personality: ").append(ch.personality()).append('\n');
        if (!ch.scenario().isBlank()) card.append("Scenario: ").append(ch.scenario()).append('\n');
        if (!pe.description().isBlank()) card.append(pe.description()).append('\n');
        if (!card.isEmpty()) arr.add(msg("system", mac(card.toString().trim(), ch.name(), user)));

        if (activeAn && authorNote.position() == 2 && !anText.isBlank()) {
            arr.add(msg(authorNote.role(), anText));
        }

        for (TavernClient.PresetPrompt pp : presetPlan.beforeHistory()) {
            String content = mac(pp.content(), ch.name(), user);
            if (!content.isBlank()) arr.add(msg(pp.role(), content));
        }

        String nsfw = mac(st.nsfwPrompt(), ch.name(), user);
        if (!nsfw.isBlank()) arr.add(msg("system", nsfw));

        arr.add(msg("system", mac(Tuning.chatHint(), ch.name(), user)));
        String state;
        if (mode == CompanionEntity.FOLLOW) {
            String leader = leaderName == null || leaderName.isBlank() ? "another player" : leaderName;
            state = followingOther ? Tuning.STATE_FOLLOWING_OTHER.formatted(leader, leader) : Tuning.STATE_FOLLOWING;
        } else if (mode == CompanionEntity.STAY) {
            state = Tuning.STATE_STAYING;
        } else {
            state = Tuning.STATE_FREE;
        }
        String nearbyPart = (nearby == null || nearby.isEmpty()) ? "" : " " + nearby;
        String combatPart = (combat == null || combat.isEmpty()) ? "" : " " + combat;
        arr.add(msg("system", mac("[Game World Context — silent background reference] "
                + Tuning.MARKER_HINT + " " + state
                + " Your health: " + health + "."
                + " Your gear: " + gear + "."
                + " Surroundings: " + world + "."
                + nearbyPart + combatPart + " " + seen
                + " " + Tuning.WORLD_CONTEXT_NOTE, ch.name(), user)));
        arr.add(msg("system", mac(Relation.of(affinity).prompt + " (Your relationship score with {{user}} is " + affinity
                + " on a scale from " + AffinityRules.MIN + " to " + AffinityRules.MAX + ".) " + Tuning.REACTION_HINT, ch.name(), user)));

        appendExampleDialogues(arr, ch, st, user, lore);

        String newChat = mac(st.newChatPrompt(), ch.name(), user);
        if (!newChat.isBlank()) arr.add(msg("system", newChat));

        // Собираем глубинные вставки (World Info @Depth + Author's Note WI + пресет @Depth + Author's Note чата + Character's Note depth_prompt)
        List<Lorebook.DepthInjection> injections = new ArrayList<>(lore.depthInjections());
        for (Lorebook.DepthInjection pi : presetPlan.depthInjections()) {
            String formatted = mac(pi.content(), ch.name(), user);
            if (!formatted.isBlank()) {
                injections.add(new Lorebook.DepthInjection(pi.depth(), pi.role(), pi.order(), formatted));
            }
        }
        if (activeAn && authorNote.position() == 1 && !anText.isBlank()) {
            injections.add(new Lorebook.DepthInjection(authorNote.depth(), authorNote.role(), 0, anText));
        }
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

        for (TavernClient.PresetPrompt pp : presetPlan.afterHistory()) {
            String content = mac(pp.content(), ch.name(), user);
            if (!content.isBlank()) arr.add(msg(pp.role(), content));
        }

        String phi = mac(st.postHistoryInstructions(ch.postHistoryInstructions()), ch.name(), user);
        if (!phi.isBlank()) arr.add(msg("system", phi));

        arr.add(msg("system", mac(Tuning.postHistoryReminder(), ch.name(), user)));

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
        return s.replace("{{charIfNotGroup}}", ch)
                .replace("{{char}}", ch).replace("{{user}}", user)
                .replace("{{CHAR}}", ch).replace("{{USER}}", user)
                .replace("<BOT>", ch).replace("<USER>", user);
    }

    private static void tell(ServerPlayer sp, CompanionEntity c, ChatLine line) {
        PacketDistributor.sendToPlayer(sp, new ChatReplyPayload(c.getId(), line));
    }
}