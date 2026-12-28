package com.murong.stcraft.group;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.Tuning;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.entity.Graveyard;
import com.murong.stcraft.network.*;
import com.murong.stcraft.tavern.*;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Оркестратор групповых диалогов (/gm, /rm, окна /group chat), синхронизации с группами SillyTavern и Auto Mode.
 */
public final class GroupChatService
{
    private GroupChatService() {}

    public enum MemberState { AVAILABLE, OUT_OF_RANGE, MUTED, DEAD, NON_EXISTENT, BUSY }

    public record ResolvedMember(
            String avatar,
            String displayName,
            MemberState state,
            CompanionEntity entity,
            double sortDistance
    ) {}

    private record PendingChunkWait(
            Set<String> avatars,
            int remainingTicks,
            Runnable onReady
    ) {}

    private static final List<PendingChunkWait> CHUNK_WAITS = new ArrayList<>();
    private static final Set<String> DIRTY_TAVERN_GROUPS = ConcurrentHashMap.newKeySet();

    public static void markLocalDirty(PartyGroup group)
    {
        if (group != null) DIRTY_TAVERN_GROUPS.add(group.key());
    }

    public static void onServerTick(MinecraftServer server)
    {
        for (PartyGroup g : GroupManager.get(server).allGroups()) {
            g.tickGui();
        }

        if (!CHUNK_WAITS.isEmpty()) {
            List<Runnable> readyCallbacks = new ArrayList<>();
            ListIterator<PendingChunkWait> it = CHUNK_WAITS.listIterator();
            while (it.hasNext()) {
                PendingChunkWait w = it.next();
                boolean allLoaded = true;
                for (String av : w.avatars()) {
                    if (findLoadedCompanion(server, av) == null) {
                        allLoaded = false;
                        break;
                    }
                }
                if (allLoaded || w.remainingTicks() <= 1) {
                    it.remove();
                    readyCallbacks.add(w.onReady());
                } else {
                    it.set(new PendingChunkWait(w.avatars(), w.remainingTicks() - 1, w.onReady()));
                }
            }
            for (Runnable cb : readyCallbacks) {
                try {
                    cb.run();
                } catch (Throwable t) {
                    STCraft.LOGGER.error("Error after chunk wait for radio chat", t);
                }
            }
        }

        if (server.getTickCount() % 20 == 0) {
            tickAutoMode(server);
        }
    }

    private static void tickAutoMode(MinecraftServer server)
    {
        long now = server.overworld().getGameTime();
        GroupManager gm = GroupManager.get(server);
        for (PartyGroup group : gm.allGroups()) {
            if (!group.isAutoModeEnabled() || group.isGenerating()) continue;
            UUID pid = group.activePlayer();
            if (pid == null) continue;
            ServerPlayer sp = server.getPlayerList().getPlayer(pid);
            if (sp == null) continue;
            if (now < group.nextAutoTickGameTime()) continue;
            triggerAutoTurn(sp, group);
        }
    }

    /** Собирает компактный список участников со статусами и дистанцией для тултипа в GUI и /group list. */
    public static List<GroupMemberInfo> buildMemberInfos(MinecraftServer server, ServerPlayer viewer, PartyGroup group)
    {
        Graveyard gy = Graveyard.get(server);
        double range = Tuning.chatRange();
        List<GroupMemberInfo> list = new ArrayList<>(group.members().size());

        for (String av : group.members()) {
            CompanionEntity live = findLoadedCompanion(server, av);
            if (live != null) {
                group.updateMemberName(av, live.getName().getString());
            }
            String name = group.displayNameOf(av);

            if (group.isMuted(av)) {
                list.add(new GroupMemberInfo(name, GroupMemberInfo.MUTED, -1));
                continue;
            }
            boolean dead = gy.waiting(av) != null;
            boolean exists = live != null || gy.whereIs(av) != null;
            if (dead || !exists) {
                list.add(new GroupMemberInfo(name, GroupMemberInfo.DEAD_OR_MISSING, -1));
                continue;
            }
            if (viewer != null && live != null && live.level() == viewer.level()) {
                double d = Math.sqrt(live.distanceToSqr(viewer));
                int blocks = (int) Math.round(d);
                int st = d <= range ? GroupMemberInfo.ALIVE_NEAR : GroupMemberInfo.ALIVE_FAR;
                list.add(new GroupMemberInfo(name, st, blocks));
            } else {
                list.add(new GroupMemberInfo(name, GroupMemberInfo.ALIVE_FAR, -1));
            }
        }
        return list;
    }

    // ---------- Открытие и пакеты окна GroupChatScreen ----------

    public static void openChatScreen(ServerPlayer sp)
    {
        MinecraftServer server = sp.server;
        PartyGroup group = GroupManager.get(server).getPlayerGroup(sp.getUUID());
        if (group == null) {
            sp.sendSystemMessage(Component.translatable("stcraft.group.not_in_group").withStyle(ChatFormatting.RED));
            return;
        }

        String selPersona = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        String chatId = ensureChatId(server, group);

        syncGroupWithTavern(server, group, false)
                .exceptionally(e -> null)
                .thenCompose(v -> TavernCommands.CLIENT.getSettings())
                .thenCompose(st -> TavernCommands.CLIENT.getGroupChat(chatId).thenApply(chat -> Map.entry(st, chat)))
                .whenComplete((pair, err) -> server.execute(() -> {
                    List<GroupMemberInfo> memberInfos = buildMemberInfos(server, sp, group);
                    if (err == null) {
                        Persona pe = PersonaService.pick(pair.getKey(), selPersona, nick);
                        PersonaService.cacheName(sp, pe.name());
                        List<GroupChatLine> recent = pair.getValue().recentGroupChatLines(Tuning.historyMax());
                        group.setGuiOpen(true);
                        PacketDistributor.sendToPlayer(sp, new OpenGroupChatPayload(
                                group.name(),
                                pe.name(),
                                memberInfos,
                                group.isAutoRadioMode(),
                                group.isAutoModeEnabled(),
                                group.autoDelaySeconds(),
                                group.isGenerating(),
                                "",
                                recent
                        ));
                    } else {
                        group.setGuiOpen(true);
                        PacketDistributor.sendToPlayer(sp, new OpenGroupChatPayload(
                                group.name(),
                                PersonaService.displayName(sp),
                                memberInfos,
                                group.isAutoRadioMode(),
                                group.isAutoModeEnabled(),
                                group.autoDelaySeconds(),
                                group.isGenerating(),
                                "",
                                List.of()
                        ));
                        deliverError(sp, group, err, false);
                    }
                }));
    }

    public static void handleGuiState(GroupChatStatePayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            PartyGroup group = GroupManager.get(sp.server).getPlayerGroup(sp.getUUID());
            if (group == null) return;
            group.setGuiOpen(p.open());
            if (p.open()) {
                PacketDistributor.sendToPlayer(sp,
                        new GroupMembersPayload(group.name(), buildMemberInfos(sp.server, sp, group)));
            }
        });
    }

    public static void handleGuiSend(GroupChatSendPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            String text = p.text() == null ? "" : p.text().trim();
            if (text.isEmpty() || text.length() > Tuning.chatInputMax()) return;
            sendGroupMessageInternal(sp, text, p.radio(), true);
        });
    }

    public static void handleGuiAction(GroupChatActionPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp)) return;
            MinecraftServer server = sp.server;
            PartyGroup group = GroupManager.get(server).getPlayerGroup(sp.getUUID());
            if (group == null) return;

            if (p.action() == GroupChatActionPayload.TOGGLE_AUTO) {
                boolean next = !group.isAutoModeEnabled();
                group.setAutoMode(next, p.radio(), server.overworld().getGameTime());
                sendHistorySnapshot(sp, group);
                return;
            }
            if (p.action() == GroupChatActionPayload.DELETE_LAST) {
                deleteLastGroupMessage(sp, group);
            } else if (p.action() == GroupChatActionPayload.REGENERATE) {
                regenerateGroupRound(sp, group, p.radio());
            }
        });
    }

    private static void sendHistorySnapshot(ServerPlayer sp, PartyGroup group)
    {
        MinecraftServer server = sp.server;
        String chatId = ensureChatId(server, group);
        TavernCommands.CLIENT.getGroupChat(chatId).whenComplete((chat, err) -> server.execute(() -> {
            if (err != null) {
                deliverError(sp, group, err, false);
                return;
            }
            PacketDistributor.sendToPlayer(sp, new GroupChatHistoryPayload(
                    group.name(),
                    buildMemberInfos(server, sp, group),
                    group.isAutoModeEnabled(),
                    group.autoDelaySeconds(),
                    group.isGenerating(),
                    "",
                    chat.recentGroupChatLines(Tuning.historyMax())
            ));
        }));
    }

    private static void deleteLastGroupMessage(ServerPlayer sp, PartyGroup group)
    {
        if (group.isGenerating()) {
            deliverErrorLine(sp, group, new ChatLine(ChatLine.ERROR, "stcraft.chat.busy"), false);
            return;
        }
        MinecraftServer server = sp.server;
        group.setGenerating(true);
        String chatId = ensureChatId(server, group);
        TavernClient client = TavernCommands.CLIENT;

        client.withChatLock("group:" + chatId, () ->
                client.getGroupChat(chatId).thenCompose(chat -> {
                    boolean removed = chat.removeLastDialogueMessage();
                    if (!removed) return CompletableFuture.completedFuture(chat);
                    return client.saveGroupChat(chatId, chat, false).thenApply(v -> chat);
                })
        ).whenComplete((chat, err) -> server.execute(() -> {
            group.setGenerating(false);
            if (err != null) {
                deliverError(sp, group, err, false);
                return;
            }
            PacketDistributor.sendToPlayer(sp, new GroupChatHistoryPayload(
                    group.name(),
                    buildMemberInfos(server, sp, group),
                    group.isAutoModeEnabled(),
                    group.autoDelaySeconds(),
                    false,
                    "",
                    chat.recentGroupChatLines(Tuning.historyMax())
            ));
        }));
    }

    private static void regenerateGroupRound(ServerPlayer sp, PartyGroup group, boolean isRadio)
    {
        if (group.isGenerating()) {
            deliverErrorLine(sp, group, new ChatLine(ChatLine.ERROR, "stcraft.chat.busy"), false);
            return;
        }
        MinecraftServer server = sp.server;
        group.setGenerating(true);
        if (group.isAutoModeEnabled()) {
            group.scheduleNextAutoTick(server.overworld().getGameTime());
        }

        Set<String> ticketedAvatars = isRadio ? requestChunkTicketsForUnloadedMembers(server, group) : Set.of();
        String selPersona = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();
        String chatId = ensureChatId(server, group);
        TavernClient client = TavernCommands.CLIENT;

        client.withChatLock("group:" + chatId, () ->
                client.getGroupChat(chatId).thenCompose(chat -> {
                    boolean removed = chat.removeTrailingGroupBatch();
                    if (!removed) return CompletableFuture.completedFuture(chat);
                    return client.saveGroupChat(chatId, chat, false).thenApply(v -> chat);
                })
        ).thenCompose(chat -> client.getSettings().thenApply(st -> Map.entry(st, chat)))
                .whenComplete((pair, err) -> server.execute(() -> {
                    if (err != null) {
                        group.setGenerating(false);
                        deliverError(sp, group, err, false);
                        return;
                    }
                    TavernClient.Settings settings = pair.getKey();
                    TavernChat chat = pair.getValue();
                    Persona pe = PersonaService.pick(settings, selPersona, nick);
                    PersonaService.cacheName(sp, pe.name());
                    String lastUserText = chat.lastUserMessageText();

                    List<GroupMemberInfo> memberInfos = buildMemberInfos(server, sp, group);
                    if (lastUserText == null || lastUserText.isBlank()) {
                        group.setGenerating(false);
                        PacketDistributor.sendToPlayer(sp, new GroupChatHistoryPayload(
                                group.name(), memberInfos, group.isAutoModeEnabled(), group.autoDelaySeconds(),
                                false, "", chat.recentGroupChatLines(Tuning.historyMax())));
                        return;
                    }

                    Runnable proceed = () -> {
                        List<ResolvedMember> queue = buildResponderQueue(sp, group, lastUserText, isRadio).queue();
                        String firstSpeaker = queue.isEmpty() ? "" : queue.get(0).displayName();
                        PacketDistributor.sendToPlayer(sp, new GroupChatHistoryPayload(
                                group.name(), buildMemberInfos(server, sp, group),
                                group.isAutoModeEnabled(), group.autoDelaySeconds(),
                                !queue.isEmpty(), firstSpeaker, chat.recentGroupChatLines(Tuning.historyMax())));
                        if (queue.isEmpty()) {
                            group.setGenerating(false);
                            return;
                        }
                        List<String> groupMemberNames = group.members().stream().map(group::displayNameOf).toList();
                        runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                                queue, 0, isRadio, false, System.currentTimeMillis());
                    };
                    if (!ticketedAvatars.isEmpty() && hasStillUnloaded(server, ticketedAvatars)) {
                        CHUNK_WAITS.add(new PendingChunkWait(ticketedAvatars, 8, proceed));
                    } else {
                        proceed.run();
                    }
                }));
    }

    // ---------- Синхронизация с SillyTavern ----------

    public static CompletableFuture<Void> syncGroupWithTavern(MinecraftServer server, PartyGroup group, boolean pushLocalChanges)
    {
        if (pushLocalChanges) DIRTY_TAVERN_GROUPS.add(group.key());
        boolean mustPush = DIRTY_TAVERN_GROUPS.contains(group.key());
        TavernClient client = TavernCommands.CLIENT;

        return client.listCharacters()
                .exceptionally(e -> List.of())
                .thenCompose(chars -> {
                    Map<String, String> knownNames = new HashMap<>();
                    for (TavernCharacter tc : chars) knownNames.put(tc.avatar(), tc.name());

                    return client.listGroups().thenCompose(tGroups -> {
                        TavernClient.TavernGroup matched = findMatchingTavernGroup(server, group, tGroups);
                        if (matched == null) {
                            String chatId = group.tavernChatId().isBlank()
                                    ? GroupManager.buildGroupChatFileName(server, group.name())
                                    : group.tavernChatId();
                            return client.createGroup(
                                    group.name(),
                                    chatId,
                                    new ArrayList<>(group.members()),
                                    new ArrayList<>(group.mutedMembers()),
                                    group.autoDelaySeconds(),
                                    group.allowSelfResponses()
                            ).thenAccept(created -> server.execute(() -> {
                                group.setTavernGroupId(created.id());
                                group.setTavernChatId(created.chatId());
                                knownNames.forEach((av, nm) -> {
                                    if (group.hasMember(av)) group.updateMemberName(av, nm);
                                });
                                DIRTY_TAVERN_GROUPS.remove(group.key());
                                GroupManager.get(server).markDirty();
                            }));
                        }

                        if (mustPush) {
                            JsonObject updated = matched.raw().deepCopy();
                            updated.addProperty("name", group.name());
                            JsonArray mArr = new JsonArray();
                            for (String m : group.members()) mArr.add(m);
                            updated.add("members", mArr);

                            JsonArray dArr = new JsonArray();
                            for (String d : group.mutedMembers()) dArr.add(d);
                            updated.add("disabled_members", dArr);

                            updated.addProperty("auto_mode_delay", group.autoDelaySeconds());
                            if (!group.tavernChatId().isBlank()) {
                                updated.addProperty("chat_id", group.tavernChatId());
                            }
                            return client.editGroup(updated).thenAccept(v -> server.execute(() -> {
                                group.setTavernGroupId(matched.id());
                                if (group.tavernChatId().isBlank()) group.setTavernChatId(matched.chatId());
                                group.setAllowSelfResponses(matched.allowSelfResponses());
                                knownNames.forEach((av, nm) -> {
                                    if (group.hasMember(av)) group.updateMemberName(av, nm);
                                });
                                DIRTY_TAVERN_GROUPS.remove(group.key());
                                GroupManager.get(server).markDirty();
                            }));
                        } else {
                            server.execute(() -> {
                                group.setTavernGroupId(matched.id());
                                if (!matched.chatId().isBlank()) group.setTavernChatId(matched.chatId());
                                group.setAutoDelaySeconds(matched.autoModeDelay());
                                group.setAllowSelfResponses(matched.allowSelfResponses());
                                group.syncMembersFromTavern(matched.members(), matched.disabledMembers(), knownNames);
                                GroupManager.get(server).markDirty();
                            });
                            return CompletableFuture.completedFuture(null);
                        }
                    });
                });
    }

    public static CompletableFuture<Void> discoverTavernGroups(MinecraftServer server)
    {
        TavernClient client = TavernCommands.CLIENT;
        return client.listCharacters()
                .exceptionally(e -> List.of())
                .thenCompose(chars -> {
                    Map<String, String> knownNames = new HashMap<>();
                    for (TavernCharacter tc : chars) knownNames.put(tc.avatar(), tc.name());
                    return client.listGroups().thenAccept(tGroups -> server.execute(() -> {
                        GroupManager gm = GroupManager.get(server);
                        for (TavernClient.TavernGroup tg : tGroups) {
                            if (tg.name().isBlank()) continue;
                            if (GroupManager.belongsToOtherWorld(server, tg.chatId())) continue;
                            PartyGroup local = gm.getByName(tg.name());
                            if (local == null) {
                                gm.importTavernGroup(tg.name(), tg.id(), tg.chatId(),
                                        tg.members(), tg.disabledMembers(), knownNames,
                                        tg.autoModeDelay(), tg.allowSelfResponses());
                            } else if (!DIRTY_TAVERN_GROUPS.contains(local.key())
                                    && (tg.id().equals(local.tavernGroupId()) || local.tavernGroupId().isBlank())) {
                                local.setTavernGroupId(tg.id());
                                if (!tg.chatId().isBlank()) local.setTavernChatId(tg.chatId());
                                local.setAutoDelaySeconds(tg.autoModeDelay());
                                local.setAllowSelfResponses(tg.allowSelfResponses());
                                local.syncMembersFromTavern(tg.members(), tg.disabledMembers(), knownNames);
                                gm.markDirty();
                            }
                        }
                    }));
                });
    }

    private static TavernClient.TavernGroup findMatchingTavernGroup(
            MinecraftServer server,
            PartyGroup group,
            List<TavernClient.TavernGroup> tGroups
    ) {
        if (!group.tavernGroupId().isBlank()) {
            for (TavernClient.TavernGroup tg : tGroups) {
                if (group.tavernGroupId().equals(tg.id())) return tg;
            }
        }
        if (!group.tavernChatId().isBlank()) {
            for (TavernClient.TavernGroup tg : tGroups) {
                if (group.tavernChatId().equals(tg.chatId())) return tg;
            }
        }
        for (TavernClient.TavernGroup tg : tGroups) {
            if (tg.name().equalsIgnoreCase(group.name()) && !GroupManager.belongsToOtherWorld(server, tg.chatId())) {
                return tg;
            }
        }
        return null;
    }

    // ---------- Отправка сообщений (/gm, /rm и окно GroupChatScreen) ----------

    public static void sendPlayerGroupMessage(ServerPlayer sp, String rawMessage, boolean isRadio)
    {
        sendGroupMessageInternal(sp, rawMessage, isRadio, false);
    }

    private static void sendGroupMessageInternal(ServerPlayer sp, String rawMessage, boolean isRadio, boolean sentFromGui)
    {
        MinecraftServer server = sp.server;
        GroupManager gm = GroupManager.get(server);
        PartyGroup group = gm.getPlayerGroup(sp.getUUID());
        if (group == null) {
            sp.sendSystemMessage(Component.translatable("stcraft.group.not_in_group").withStyle(ChatFormatting.RED));
            return;
        }
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (trimmed.isEmpty() || trimmed.length() > Tuning.chatInputMax()) return;
        if (group.isGenerating()) {
            deliverErrorLine(sp, group, new ChatLine(ChatLine.ERROR, "stcraft.chat.busy"), false);
            return;
        }

        group.setGenerating(true);
        if (group.isAutoModeEnabled()) {
            group.scheduleNextAutoTick(server.overworld().getGameTime());
        }

        Set<String> ticketedAvatars = isRadio ? requestChunkTicketsForUnloadedMembers(server, group) : Set.of();
        String selPersona = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();

        syncGroupWithTavern(server, group, false)
                .exceptionally(err -> {
                    STCraft.LOGGER.warn("Group sync warning before message: {}", err.toString());
                    return null;
                })
                .thenCompose(v -> TavernCommands.CLIENT.getSettings())
                .whenComplete((settings, err) -> server.execute(() -> {
                    if (err != null) {
                        group.setGenerating(false);
                        deliverError(sp, group, err, false);
                        return;
                    }
                    Persona pe = PersonaService.pick(settings, selPersona, nick);
                    PersonaService.cacheName(sp, pe.name());
                    Runnable proceed = () -> executePlayerGroupRound(sp, group, trimmed, isRadio, sentFromGui, settings, pe);
                    if (!ticketedAvatars.isEmpty() && hasStillUnloaded(server, ticketedAvatars)) {
                        CHUNK_WAITS.add(new PendingChunkWait(ticketedAvatars, 8, proceed));
                    } else {
                        proceed.run();
                    }
                }));
    }

    private record QueueBuildResult(MentionParser.Parsed<String> parsed, List<ResolvedMember> queue) {}

    private static QueueBuildResult buildResponderQueue(
            ServerPlayer sp,
            PartyGroup group,
            String rawMessage,
            boolean isRadio
    ) {
        MinecraftServer server = sp.server;
        Map<String, ResolvedMember> resolved = resolveGroupMembers(server, sp, group, isRadio);

        List<MentionParser.Candidate<String>> candidates = new ArrayList<>();
        for (ResolvedMember rm : resolved.values()) {
            candidates.add(new MentionParser.Candidate<>(rm.avatar(), rm.displayName(), true, rm.sortDistance(), rm.avatar()));
        }
        for (ServerLevel lvl : server.getAllLevels()) {
            for (CompanionEntity c : lvl.getEntities(STCraft.COMPANION.get(),
                    x -> x.isAlive() && !x.isDeadOrDying() && !x.getAvatar().isEmpty())) {
                if (resolved.containsKey(c.getAvatar())) continue;
                double d = sortDistance(sp, c);
                candidates.add(new MentionParser.Candidate<>(c.getAvatar(), c.getName().getString(), false, d, c.getAvatar()));
            }
        }

        MentionParser.Parsed<String> parsed = MentionParser.parse(rawMessage, candidates);
        List<ResolvedMember> queue = new ArrayList<>();

        if (parsed.hasMentions()) {
            for (MentionParser.Candidate<String> mc : parsed.mentions()) {
                ResolvedMember rm = resolved.get(mc.value());
                if (rm != null && rm.state() == MemberState.AVAILABLE) {
                    queue.add(rm);
                }
            }
        } else {
            for (ResolvedMember rm : resolved.values()) {
                if (rm.state() == MemberState.AVAILABLE) {
                    queue.add(rm);
                }
            }
            queue.sort(Comparator.comparingDouble(ResolvedMember::sortDistance));
        }

        return new QueueBuildResult(parsed, queue);
    }

    private static void executePlayerGroupRound(
            ServerPlayer sp,
            PartyGroup group,
            String rawMessage,
            boolean isRadio,
            boolean sentFromGui,
            TavernClient.Settings settings,
            Persona pe
    ) {
        MinecraftServer server = sp.server;
        QueueBuildResult built = buildResponderQueue(sp, group, rawMessage, isRadio);
        MentionParser.Parsed<String> parsed = built.parsed();
        List<ResolvedMember> queue = built.queue();

        if (!parsed.hasMessageContent() || parsed.cleanText().isEmpty()) {
            group.setGenerating(false);
            if (group.isGuiOpen()) {
                PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                        group.name(), new GroupChatLine(ChatLine.COMPANION, "", ""), false, ""));
            }
            return;
        }

        if (!sentFromGui) {
            if (group.isGuiOpen()) {
                PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                        group.name(),
                        new GroupChatLine(ChatLine.PLAYER, pe.name(), parsed.rawText()),
                        !queue.isEmpty(),
                        queue.isEmpty() ? "" : queue.get(0).displayName()
                ));
            } else {
                sp.sendSystemMessage(ChatFormat.speaker(pe.name(), ChatFormatting.GOLD,
                        parsed.formatHighlighted(ChatFormatting.WHITE, ChatFormatting.AQUA)));
            }
        } else if (group.isGuiOpen()) {
            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                    group.name(),
                    new GroupChatLine(ChatLine.COMPANION, "", ""),
                    !queue.isEmpty(),
                    queue.isEmpty() ? "" : queue.get(0).displayName()
            ));
        }

        String chatId = ensureChatId(server, group);
        List<String> groupMemberNames = group.members().stream().map(group::displayNameOf).toList();
        long batchGenId = System.currentTimeMillis();

        appendUserToGroupChat(chatId, pe, parsed.cleanText())
                .whenComplete((v, saveErr) -> server.execute(() -> {
                    if (saveErr != null) {
                        group.setGenerating(false);
                        deliverError(sp, group, saveErr, false);
                        return;
                    }
                    if (queue.isEmpty()) {
                        group.setGenerating(false);
                        if (group.isAutoModeEnabled()) {
                            group.scheduleNextAutoTick(server.overworld().getGameTime());
                        }
                        if (group.isGuiOpen()) {
                            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                                    group.name(), new GroupChatLine(ChatLine.COMPANION, "", ""), false, ""));
                        }
                        return;
                    }
                    runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                            queue, 0, isRadio, false, batchGenId);
                }));
    }

    // ---------- Auto Mode ----------

    private static void triggerAutoTurn(ServerPlayer sp, PartyGroup group)
    {
        MinecraftServer server = sp.server;
        group.setGenerating(true);
        boolean isRadio = group.isAutoRadioMode();
        Set<String> ticketedAvatars = isRadio ? requestChunkTicketsForUnloadedMembers(server, group) : Set.of();

        String selPersona = PersonaService.selected(sp);
        String nick = sp.getGameProfile().getName();

        syncGroupWithTavern(server, group, false)
                .exceptionally(e -> null)
                .thenCompose(v -> TavernCommands.CLIENT.getSettings())
                .thenCompose(st -> {
                    String chatId = ensureChatId(server, group);
                    return TavernCommands.CLIENT.getGroupChat(chatId).thenApply(chat -> Map.entry(st, chat));
                })
                .whenComplete((pair, err) -> server.execute(() -> {
                    if (err != null || !group.isAutoModeEnabled()) {
                        group.setGenerating(false);
                        if (group.isAutoModeEnabled()) {
                            group.scheduleNextAutoTick(server.overworld().getGameTime());
                        }
                        return;
                    }
                    TavernClient.Settings settings = pair.getKey();
                    TavernChat chat = pair.getValue();
                    Persona pe = PersonaService.pick(settings, selPersona, nick);
                    PersonaService.cacheName(sp, pe.name());

                    Runnable proceed = () -> executeAutoTurnSelection(sp, group, isRadio, settings, pe, chat);
                    if (!ticketedAvatars.isEmpty() && hasStillUnloaded(server, ticketedAvatars)) {
                        CHUNK_WAITS.add(new PendingChunkWait(ticketedAvatars, 8, proceed));
                    } else {
                        proceed.run();
                    }
                }));
    }

    private static void executeAutoTurnSelection(
            ServerPlayer sp,
            PartyGroup group,
            boolean isRadio,
            TavernClient.Settings settings,
            Persona pe,
            TavernChat chat
    ) {
        MinecraftServer server = sp.server;
        if (!group.isAutoModeEnabled()) {
            group.setGenerating(false);
            return;
        }

        Map<String, ResolvedMember> resolved = resolveGroupMembers(server, sp, group, isRadio);
        List<ResolvedMember> available = new ArrayList<>();
        for (ResolvedMember rm : resolved.values()) {
            if (rm.state() == MemberState.AVAILABLE) available.add(rm);
        }
        available.sort(Comparator.comparingDouble(ResolvedMember::sortDistance));

        if (available.isEmpty()) {
            group.setGenerating(false);
            group.scheduleNextAutoTick(server.overworld().getGameTime());
            return;
        }

        List<TavernChat.GroupEntry> entries = chat.toGroupEntries();
        TavernChat.GroupEntry lastEntry = entries.isEmpty() ? null : entries.get(entries.size() - 1);

        List<ResolvedMember> eligible = new ArrayList<>();
        for (ResolvedMember rm : available) {
            if (!group.allowSelfResponses() && lastEntry != null && !lastEntry.isUser()) {
                boolean wasLast = rm.avatar().equals(lastEntry.originalAvatar())
                        || rm.displayName().equalsIgnoreCase(lastEntry.speakerName());
                if (wasLast) continue;
            }
            eligible.add(rm);
        }

        if (eligible.isEmpty()) {
            group.setGenerating(false);
            group.scheduleNextAutoTick(server.overworld().getGameTime());
            return;
        }

        ResolvedMember chosen = pickNextAutoSpeaker(eligible, entries, lastEntry);
        if (group.isGuiOpen()) {
            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                    group.name(), new GroupChatLine(ChatLine.COMPANION, "", ""), true, chosen.displayName()));
        }
        String chatId = ensureChatId(server, group);
        List<String> groupMemberNames = group.members().stream().map(group::displayNameOf).toList();
        runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                List.of(chosen), 0, isRadio, true, System.currentTimeMillis());
    }

    private static ResolvedMember pickNextAutoSpeaker(
            List<ResolvedMember> eligible,
            List<TavernChat.GroupEntry> entries,
            TavernChat.GroupEntry lastEntry
    ) {
        if (lastEntry != null && !lastEntry.text().isBlank()) {
            String lower = lastEntry.text().toLowerCase(Locale.ROOT);
            for (ResolvedMember rm : eligible) {
                String full = rm.displayName().toLowerCase(Locale.ROOT);
                String first = full.split("\\s+", 2)[0];
                if ((!full.isEmpty() && lower.contains(full))
                        || (first.length() >= 3 && lower.contains(first))) {
                    return rm;
                }
            }
        }

        Set<String> spokenSinceUser = new HashSet<>();
        Map<String, Integer> lastSpokenIdx = new HashMap<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            TavernChat.GroupEntry ge = entries.get(i);
            if (ge.isUser()) break;
            if (!ge.originalAvatar().isBlank()) {
                spokenSinceUser.add(ge.originalAvatar());
                lastSpokenIdx.putIfAbsent(ge.originalAvatar(), i);
            }
        }
        for (ResolvedMember rm : eligible) {
            if (!spokenSinceUser.contains(rm.avatar())) {
                return rm;
            }
        }

        ResolvedMember best = eligible.get(0);
        int oldestIdx = lastSpokenIdx.getOrDefault(best.avatar(), Integer.MIN_VALUE);
        for (int i = 1; i < eligible.size(); i++) {
            ResolvedMember cand = eligible.get(i);
            int idx = lastSpokenIdx.getOrDefault(cand.avatar(), Integer.MIN_VALUE);
            if (idx < oldestIdx) {
                oldestIdx = idx;
                best = cand;
            }
        }
        return best;
    }

    // ---------- Каскадная генерация ----------

    private static void runResponderChain(
            ServerPlayer sp,
            PartyGroup group,
            String chatId,
            TavernClient.Settings settings,
            Persona pe,
            List<String> groupMemberNames,
            List<ResolvedMember> queue,
            int index,
            boolean isRadio,
            boolean isAutoMode,
            long batchGenId
    ) {
        MinecraftServer server = sp.server;
        if (index >= queue.size() || sp.hasDisconnected() || GroupManager.get(server).getByName(group.name()) != group) {
            group.setGenerating(false);
            if (group.isAutoModeEnabled()) {
                group.scheduleNextAutoTick(server.overworld().getGameTime());
            }
            if (group.isGuiOpen() && !sp.hasDisconnected()) {
                PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                        group.name(), new GroupChatLine(ChatLine.COMPANION, "", ""), false, ""));
            }
            return;
        }

        ResolvedMember target = queue.get(index);
        CompanionEntity c = target.entity();
        double range = Tuning.chatRange();

        if (c == null || !c.isAlive() || c.isDeadOrDying()
                || group.isMuted(target.avatar())
                || c.isBusy()
                || (!isRadio && (c.level() != sp.level() || c.distanceToSqr(sp) > range * range))) {
            runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                    queue, index + 1, isRadio, isAutoMode, batchGenId);
            return;
        }

        c.setBusy(true);
        if (!isRadio && !c.isFollowingOther(sp)) {
            c.wake();
        }

        int mode = c.getMode();
        boolean followingOther = c.isFollowingOther(sp);
        String leaderName = followingOther ? c.resolveFollowName(server) : "";
        int affinity = c.getAffinity(sp.getUUID());
        String health = c.describeHealth();
        String gear = c.describeGear();
        String world = c.describeWorld();
        String nearby = c.describeNearby();
        String seen = c.describePlayer(sp);
        String combat = c.describeCombat();

        boolean sameDim = c.level() == sp.level();
        double distBlocks = sameDim ? Math.sqrt(c.distanceToSqr(sp)) : -1.0;
        boolean isFar = !sameDim || distBlocks > range;
        String distLabel = sameDim
                ? ((int) Math.round(distBlocks) + " blocks away")
                : ("in another dimension: " + c.level().dimension().location());

        boolean stream = Tuning.streaming();
        StringBuffer rawBuf = new StringBuffer();
        MarkerFilter liveFilter = new MarkerFilter();
        String speakerLabel = target.displayName();
        Consumer<String> onDelta = stream ? d -> {
            rawBuf.append(d);
            String safe = liveFilter.accept(d);
            if (!safe.isEmpty()) {
                server.execute(() -> {
                    if (group.isGuiOpen() && !sp.hasDisconnected()) {
                        PacketDistributor.sendToPlayer(sp,
                                new GroupChatDeltaPayload(group.name(), speakerLabel, safe));
                    }
                });
            }
        } : null;

        TavernClient client = TavernCommands.CLIENT;
        client.getCharacter(target.avatar())
                .thenCompose(ch -> client.getGroupChat(chatId).thenCompose(groupChat -> {
                    Lorebook.BookPlan plan = Lorebook.planBooks(ch, settings, pe);
                    return client.getWorldInfos(plan.allBooksToFetch()).thenCompose(books -> {
                        JsonArray prompt = ChatService.buildGroupMessages(
                                ch, settings, pe, groupChat.toGroupEntries(), groupChat.authorNote(), groupMemberNames,
                                isRadio, isFar, distLabel, isAutoMode,
                                mode, followingOther, leaderName, health, gear, world, nearby, seen, combat, affinity,
                                plan, books);
                        return client.generate(prompt, ch.name(), pe.name(), groupMemberNames, settings, stream, onDelta)
                                .handle((reply, genErr) -> new StepOutcome(ch, reply, genErr));
                    });
                }))
                .whenComplete((outcome, loadErr) -> server.execute(() -> {
                    boolean hasMore = (index + 1) < queue.size();
                    String nextSpeaker = hasMore ? queue.get(index + 1).displayName() : "";

                    if (loadErr != null) {
                        c.setBusy(false);
                        deliverError(sp, group, loadErr, hasMore, nextSpeaker);
                        runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                                queue, index + 1, isRadio, isAutoMode, batchGenId);
                        return;
                    }

                    TavernCharacter ch = outcome.ch();
                    group.updateMemberName(ch.avatar(), ch.name());

                    Throwable genErr = outcome.genError();
                    String srcText = genErr == null ? outcome.rawReply() : rawBuf.toString();
                    MarkerFilter filter = new MarkerFilter();
                    String cleaned = (filter.accept(srcText == null ? "" : srcText) + filter.finish()).trim();
                    cleaned = ChatService.stripLeadingCharPrefix(cleaned, ch.name());
                    STCraft.LOGGER.info("Group reply [{}] {}: {}", group.name(), ch.name(), srcText);

                    List<ChatLine> notices = new ArrayList<>();
                    for (String m : filter.markers()) {
                        ChatLine notice = ChatService.applyMarker(sp, c, m, !isFar);
                        if (notice != null) notices.add(notice);
                    }

                    if (!cleaned.isEmpty()) {
                        boolean waitAfterReply = hasMore || !notices.isEmpty();
                        deliverCompanionReply(sp, group, ch.name(), cleaned,
                                waitAfterReply, hasMore ? nextSpeaker : "");
                    }
                    if (genErr != null) {
                        deliverError(sp, group, genErr, hasMore, nextSpeaker);
                    }
                    for (int ni = 0; ni < notices.size(); ni++) {
                        boolean waitAfterNotice = hasMore || (ni + 1 < notices.size());
                        deliverNotice(sp, group, notices.get(ni), waitAfterNotice, nextSpeaker);
                    }

                    if (!cleaned.isEmpty() || !notices.isEmpty()) {
                        String finalReply = cleaned;
                        appendCompanionToGroupChat(chatId, ch, finalReply, settings.source(), settings.model(), batchGenId, notices)
                                .whenComplete((v, saveErr) -> server.execute(() -> {
                                    c.setBusy(false);
                                    if (saveErr != null) {
                                        STCraft.LOGGER.warn("Failed saving group reply for '{}': {}", chatId, saveErr.toString());
                                        deliverError(sp, group, saveErr, hasMore, nextSpeaker);
                                    }
                                    runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                                            queue, index + 1, isRadio, isAutoMode, batchGenId);
                                }));
                    } else {
                        c.setBusy(false);
                        runResponderChain(sp, group, chatId, settings, pe, groupMemberNames,
                                queue, index + 1, isRadio, isAutoMode, batchGenId);
                    }
                }));
    }

    private record StepOutcome(TavernCharacter ch, String rawReply, Throwable genError) {}

    private static CompletableFuture<Void> appendUserToGroupChat(String chatId, Persona pe, String text)
    {
        TavernClient client = TavernCommands.CLIENT;
        return client.withChatLock("group:" + chatId, () ->
                client.getGroupChat(chatId).thenCompose(chat -> {
                    chat.markTainted();
                    chat.appendUser(pe, text);
                    return client.saveGroupChat(chatId, chat, false);
                }));
    }

    private static CompletableFuture<Void> appendCompanionToGroupChat(
            String chatId,
            TavernCharacter ch,
            String replyText,
            String api,
            String model,
            long genId,
            List<ChatLine> notices
    ) {
        TavernClient client = TavernCommands.CLIENT;
        return client.withChatLock("group:" + chatId, () ->
                client.getGroupChat(chatId).thenCompose(chat -> {
                    chat.markTainted();
                    if (!replyText.isEmpty()) {
                        chat.appendGroupCompanion(ch, replyText, api, model, genId);
                    }
                    for (ChatLine n : notices) {
                        chat.appendNotice(n);
                    }
                    return client.saveGroupChat(chatId, chat, false);
                }));
    }

    // ---------- Доставка реплик ----------

    private static void deliverCompanionReply(
            ServerPlayer sp,
            PartyGroup group,
            String charName,
            String text,
            boolean moreWaiting,
            String nextSpeaker
    ) {
        if (group.isGuiOpen()) {
            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                    group.name(),
                    new GroupChatLine(ChatLine.COMPANION, charName, text),
                    moreWaiting,
                    nextSpeaker
            ));
        } else {
            sp.sendSystemMessage(ChatFormat.speakerMarkdown(charName, ChatFormatting.AQUA, text));
        }
    }

    private static void deliverNotice(
            ServerPlayer sp,
            PartyGroup group,
            ChatLine notice,
            boolean moreWaiting,
            String nextSpeaker
    ) {
        if (group.isGuiOpen()) {
            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                    group.name(),
                    GroupChatLine.fromNotice(notice),
                    moreWaiting,
                    nextSpeaker
            ));
        } else if (notice.role() == ChatLine.INFO) {
            sp.sendSystemMessage(ChatFormat.infoNotice(notice.text(), notice.args()));
        } else {
            sp.sendSystemMessage(ChatFormat.systemNotice(notice.text(), notice.args()));
        }
    }

    private static void deliverError(ServerPlayer sp, PartyGroup group, Throwable t, boolean moreWaiting)
    {
        deliverError(sp, group, t, moreWaiting, "");
    }

    private static void deliverError(
            ServerPlayer sp,
            PartyGroup group,
            Throwable t,
            boolean moreWaiting,
            String nextSpeaker
    ) {
        deliverErrorLine(sp, group, ChatService.errorLine(t), moreWaiting, nextSpeaker);
    }

    private static void deliverErrorLine(ServerPlayer sp, PartyGroup group, ChatLine err, boolean moreWaiting)
    {
        deliverErrorLine(sp, group, err, moreWaiting, "");
    }

    private static void deliverErrorLine(
            ServerPlayer sp,
            PartyGroup group,
            ChatLine err,
            boolean moreWaiting,
            String nextSpeaker
    ) {
        if (group != null && group.isGuiOpen()) {
            PacketDistributor.sendToPlayer(sp, new GroupChatReplyPayload(
                    group.name(),
                    GroupChatLine.fromNotice(err),
                    moreWaiting,
                    nextSpeaker
            ));
        } else {
            sp.sendSystemMessage(ChatFormat.errorNotice(err.text(), err.args()));
        }
    }

    // ---------- Поиск участников в мире ----------

    public static Map<String, ResolvedMember> resolveGroupMembers(
            MinecraftServer server,
            ServerPlayer sp,
            PartyGroup group,
            boolean isRadio
    ) {
        Graveyard gy = Graveyard.get(server);
        Map<String, CompanionEntity> loaded = new HashMap<>();
        for (ServerLevel lvl : server.getAllLevels()) {
            for (Entity en : lvl.getAllEntities()) {
                if (en instanceof CompanionEntity c && !c.getAvatar().isEmpty()) {
                    loaded.put(c.getAvatar(), c);
                }
            }
        }

        double range = Tuning.chatRange();
        double rangeSqr = range * range;
        Map<String, ResolvedMember> out = new LinkedHashMap<>();

        for (String avatar : group.members()) {
            CompanionEntity c = loaded.get(avatar);
            if (c != null && !c.isDeadOrDying() && c.isAlive()) {
                group.updateMemberName(avatar, c.getName().getString());
            }
            String displayName = group.displayNameOf(avatar);

            if (gy.waiting(avatar) != null || (c != null && (c.isDeadOrDying() || !c.isAlive()))) {
                out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.DEAD, null, Double.MAX_VALUE));
                continue;
            }

            if (c == null) {
                Graveyard.Where w = gy.whereIs(avatar);
                if (w == null) {
                    out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.NON_EXISTENT, null, Double.MAX_VALUE));
                } else {
                    MemberState st = isRadio ? MemberState.NON_EXISTENT : MemberState.OUT_OF_RANGE;
                    out.put(avatar, new ResolvedMember(avatar, displayName, st, null, Double.MAX_VALUE));
                }
                continue;
            }

            double sortDist = sortDistance(sp, c);
            if (group.isMuted(avatar)) {
                out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.MUTED, c, sortDist));
                continue;
            }

            if (!isRadio) {
                if (sp == null || c.level() != sp.level() || c.distanceToSqr(sp) > rangeSqr) {
                    out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.OUT_OF_RANGE, c, sortDist));
                    continue;
                }
            }

            if (c.isBusy()) {
                out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.BUSY, c, sortDist));
                continue;
            }

            out.put(avatar, new ResolvedMember(avatar, displayName, MemberState.AVAILABLE, c, sortDist));
        }
        return out;
    }

    private static Set<String> requestChunkTicketsForUnloadedMembers(MinecraftServer server, PartyGroup group)
    {
        Graveyard gy = Graveyard.get(server);
        Set<String> requested = new LinkedHashSet<>();
        for (String avatar : group.members()) {
            if (group.isMuted(avatar)) continue;
            if (gy.waiting(avatar) != null) continue;
            if (findLoadedCompanion(server, avatar) != null) continue;
            Graveyard.Where w = gy.whereIs(avatar);
            if (w == null) continue;

            ResourceKey<Level> dimKey = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(w.dim()));
            ServerLevel lvl = server.getLevel(dimKey);
            if (lvl == null) continue;

            ChunkPos cp = new ChunkPos(w.pos());
            lvl.getChunkSource().addRegionTicket(CompanionEntity.TICKET, cp, 2, cp);
            lvl.getChunkAt(w.pos());
            requested.add(avatar);
        }
        return requested;
    }

    private static boolean hasStillUnloaded(MinecraftServer server, Set<String> avatars)
    {
        for (String av : avatars) {
            if (findLoadedCompanion(server, av) == null) return true;
        }
        return false;
    }

    public static CompanionEntity findLoadedCompanion(MinecraftServer server, String avatar)
    {
        for (ServerLevel lvl : server.getAllLevels()) {
            for (Entity en : lvl.getAllEntities()) {
                if (en instanceof CompanionEntity c && !c.isDeadOrDying() && c.isAlive() && avatar.equals(c.getAvatar())) {
                    return c;
                }
            }
        }
        return null;
    }

    private static double sortDistance(ServerPlayer sp, CompanionEntity c)
    {
        if (sp == null) return 0.0;
        if (c.level() == sp.level()) return c.distanceToSqr(sp);
        return 1.0e15 + c.position().distanceToSqr(sp.position());
    }

    private static String ensureChatId(MinecraftServer server, PartyGroup group)
    {
        if (group.tavernChatId().isBlank()) {
            group.setTavernChatId(GroupManager.buildGroupChatFileName(server, group.name()));
            GroupManager.get(server).markDirty();
        }
        return group.tavernChatId();
    }
}
