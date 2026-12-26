package com.murong.stcraft.group;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.network.GroupMemberInfo;
import com.murong.stcraft.tavern.TavernCharacter;
import com.murong.stcraft.tavern.TavernCommands;
import com.murong.stcraft.tavern.TavernException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.*;

/**
 * Команды управления групповыми чатами (/group ...) и каналы общения (/gm, /rm).
 */
public final class GroupCommands
{
    private GroupCommands() {}

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_ALL_GROUPS = (ctx, builder) -> {
        MinecraftServer srv = ctx.getSource().getServer();
        List<String> names = GroupManager.get(srv).allGroups().stream().map(PartyGroup::name).toList();
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_FREE_GROUPS = (ctx, builder) -> {
        MinecraftServer srv = ctx.getSource().getServer();
        List<String> names = GroupManager.get(srv).allGroups().stream()
                .filter(g -> !g.hasPlayer())
                .map(PartyGroup::name)
                .toList();
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_INVITE_CHARACTERS = (ctx, builder) -> {
        MinecraftServer srv = ctx.getSource().getServer();
        ServerPlayer sp = ctx.getSource().getPlayer();
        PartyGroup current = sp == null ? null : GroupManager.get(srv).getPlayerGroup(sp.getUUID());
        Set<String> names = new LinkedHashSet<>();
        for (ServerLevel lvl : srv.getAllLevels()) {
            for (Entity en : lvl.getAllEntities()) {
                if (en instanceof CompanionEntity c && !c.isDeadOrDying() && !c.getAvatar().isEmpty()) {
                    if (current == null || !current.hasMember(c.getAvatar())) {
                        names.add(c.getName().getString());
                    }
                }
            }
        }
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_UNMUTED_MEMBERS = (ctx, builder) -> {
        ServerPlayer sp = ctx.getSource().getPlayer();
        if (sp == null) return builder.buildFuture();
        PartyGroup g = GroupManager.get(sp.server).getPlayerGroup(sp.getUUID());
        if (g == null) return builder.buildFuture();
        List<String> names = g.members().stream()
                .filter(av -> !g.isMuted(av))
                .map(g::displayNameOf)
                .toList();
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_MUTED_MEMBERS = (ctx, builder) -> {
        ServerPlayer sp = ctx.getSource().getPlayer();
        if (sp == null) return builder.buildFuture();
        PartyGroup g = GroupManager.get(sp.server).getPlayerGroup(sp.getUUID());
        if (g == null) return builder.buildFuture();
        List<String> names = g.mutedMembers().stream()
                .map(g::displayNameOf)
                .toList();
        return SharedSuggestionProvider.suggest(names, builder);
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_ALL_MEMBERS = (ctx, builder) -> {
        ServerPlayer sp = ctx.getSource().getPlayer();
        if (sp == null) return builder.buildFuture();
        PartyGroup g = GroupManager.get(sp.server).getPlayerGroup(sp.getUUID());
        if (g == null) return builder.buildFuture();
        List<String> names = g.members().stream()
                .map(g::displayNameOf)
                .toList();
        return SharedSuggestionProvider.suggest(names, builder);
    };

    public static void register(CommandDispatcher<CommandSourceStack> d)
    {
        d.register(Commands.literal("group")
                .then(Commands.literal("chat")
                        .executes(ctx -> openChat(ctx.getSource())))
                .then(Commands.literal("list")
                        .executes(ctx -> list(ctx.getSource())))
                .then(Commands.literal("create")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> create(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("join")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .suggests(SUGGEST_FREE_GROUPS)
                                .executes(ctx -> join(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("leave")
                        .executes(ctx -> leave(ctx.getSource())))
                .then(Commands.literal("disband")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .suggests(SUGGEST_ALL_GROUPS)
                                .executes(ctx -> disband(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("invite")
                        .then(Commands.argument("character", StringArgumentType.greedyString())
                                .suggests(SUGGEST_INVITE_CHARACTERS)
                                .executes(ctx -> invite(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "character")))))
                .then(Commands.literal("kick")
                        .then(Commands.argument("character", StringArgumentType.greedyString())
                                .suggests(SUGGEST_ALL_MEMBERS)
                                .executes(ctx -> kick(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "character")))))
                .then(Commands.literal("mute")
                        .then(Commands.argument("character", StringArgumentType.greedyString())
                                .suggests(SUGGEST_UNMUTED_MEMBERS)
                                .executes(ctx -> setMute(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "character"), true))))
                .then(Commands.literal("unmute")
                        .then(Commands.argument("character", StringArgumentType.greedyString())
                                .suggests(SUGGEST_MUTED_MEMBERS)
                                .executes(ctx -> setMute(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "character"), false))))
                .then(Commands.literal("auto")
                        .executes(ctx -> toggleAuto(ctx.getSource(), null))
                        .then(Commands.literal("on")
                                .executes(ctx -> toggleAuto(ctx.getSource(), "on")))
                        .then(Commands.literal("radio")
                                .executes(ctx -> toggleAuto(ctx.getSource(), "radio")))
                        .then(Commands.literal("off")
                                .executes(ctx -> toggleAuto(ctx.getSource(), "off")))
                        .then(Commands.literal("delay")
                                .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 999))
                                        .executes(ctx -> setAutoDelay(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "seconds")))))));

        d.register(Commands.literal("gm")
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> sendMessage(ctx.getSource(),
                                StringArgumentType.getString(ctx, "message"), false))));

        d.register(Commands.literal("rm")
                .then(Commands.argument("message", StringArgumentType.greedyString())
                        .executes(ctx -> sendMessage(ctx.getSource(),
                                StringArgumentType.getString(ctx, "message"), true))));
    }

    private static int openChat(CommandSourceStack src)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;
        GroupChatService.openChatScreen(sp);
        return 1;
    }

    private static int list(CommandSourceStack src)
    {
        MinecraftServer server = src.getServer();
        ServerPlayer viewer = src.getPlayer();
        GroupChatService.discoverTavernGroups(server)
                .exceptionally(e -> null)
                .whenComplete((v, err) -> server.execute(() -> {
                    Collection<PartyGroup> all = GroupManager.get(server).allGroups();
                    if (all.isEmpty()) {
                        src.sendSystemMessage(Component.translatable("stcraft.command.group.list_empty")
                                .withStyle(ChatFormatting.GRAY));
                        return;
                    }
                    src.sendSystemMessage(Component.translatable("stcraft.command.group.list", all.size())
                            .withStyle(ChatFormatting.GOLD));
                    for (PartyGroup g : all) {
                        src.sendSystemMessage(describeGroupLine(server, viewer, g));
                    }
                }));
        return 1;
    }

    private static Component describeGroupLine(MinecraftServer server, ServerPlayer viewer, PartyGroup g)
    {
        boolean isMine = viewer != null && viewer.getUUID().equals(g.activePlayer());
        List<GroupMemberInfo> infos = GroupChatService.buildMemberInfos(server, viewer, g);

        Style hoverStyle = Style.EMPTY;
        if (!infos.isEmpty()) {
            MutableComponent hover = Component.empty();
            for (int i = 0; i < infos.size(); i++) {
                if (i > 0) hover.append("\n");
                hover.append(infos.get(i).formatComponent());
            }
            hoverStyle = Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover));
        }

        MutableComponent line = Component.literal(isMine ? "* " : "• ")
                .withStyle(isMine ? ChatFormatting.GOLD : ChatFormatting.GRAY);

        MutableComponent hoverTarget = Component.empty().withStyle(hoverStyle)
                .append(Component.literal(g.name()).withStyle(isMine ? ChatFormatting.GOLD : ChatFormatting.AQUA));

        if (g.hasPlayer() && !isMine) {
            ServerPlayer online = server.getPlayerList().getPlayer(g.activePlayer());
            String pName = online != null ? online.getGameProfile().getName()
                    : (g.activePlayerName().isBlank() ? "?" : g.activePlayerName());
            hoverTarget.append(Component.literal(" (" + pName + ")").withStyle(ChatFormatting.GRAY));
        }

        if (g.isAutoModeEnabled()) {
            hoverTarget.append(Component.literal(" [")
                    .append(Component.translatable("stcraft.group.auto.on", g.autoDelaySeconds()))
                    .append("]")
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }

        hoverTarget.append(Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.translatable("stcraft.group.gui.members_count", infos.size())
                        .withStyle(ChatFormatting.GRAY));

        line.append(hoverTarget);
        return line;
    }

    private static int create(CommandSourceStack src, String rawName)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        String name = GroupManager.stripQuotes(rawName);
        if (name.isEmpty()) return 0;

        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup current = gm.getPlayerGroup(sp.getUUID());
        if (current != null) {
            src.sendFailure(Component.translatable("stcraft.command.group.already_in", current.name()));
            return 0;
        }
        if (gm.getByName(name) != null) {
            src.sendFailure(Component.translatable("stcraft.command.group.exists", name));
            return 0;
        }

        PartyGroup created = gm.createGroup(sp, name);
        if (created == null) {
            src.sendFailure(Component.translatable("stcraft.command.group.exists", name));
            return 0;
        }

        GroupChatService.syncGroupWithTavern(sp.server, created, true)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    if (err != null) {
                        STCraft.LOGGER.warn("Tavern group sync delayed for '{}': {}", created.name(), err.toString());
                    }
                    src.sendSuccess(() -> Component.translatable("stcraft.command.group.created", created.name())
                            .withStyle(ChatFormatting.GREEN), false);
                }));
        return 1;
    }

    private static int join(CommandSourceStack src, String rawName)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        String name = GroupManager.stripQuotes(rawName);
        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup current = gm.getPlayerGroup(sp.getUUID());
        if (current != null) {
            src.sendFailure(Component.translatable("stcraft.command.group.already_in", current.name()));
            return 0;
        }

        PartyGroup local = gm.getByName(name);
        if (local != null) {
            return finishJoin(src, sp, gm, local);
        }

        GroupChatService.discoverTavernGroups(sp.server)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    PartyGroup discovered = gm.getByName(name);
                    if (discovered == null) {
                        src.sendFailure(Component.translatable("stcraft.command.group.not_found", name));
                        return;
                    }
                    finishJoin(src, sp, gm, discovered);
                }));
        return 1;
    }

    private static int finishJoin(CommandSourceStack src, ServerPlayer sp, GroupManager gm, PartyGroup target)
    {
        PartyGroup cur = gm.getPlayerGroup(sp.getUUID());
        if (cur != null) {
            src.sendFailure(Component.translatable("stcraft.command.group.already_in", cur.name()));
            return 0;
        }
        if (target.hasPlayer()) {
            String occupant = target.activePlayerName().isBlank() ? "?" : target.activePlayerName();
            src.sendFailure(Component.translatable("stcraft.command.group.occupied", target.name(), occupant));
            return 0;
        }
        gm.joinGroup(sp, target);
        GroupChatService.syncGroupWithTavern(sp.server, target, false).exceptionally(e -> null);
        src.sendSuccess(() -> Component.translatable("stcraft.command.group.joined", target.name())
                .withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int leave(CommandSourceStack src)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;
        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup current = gm.getPlayerGroup(sp.getUUID());
        if (current == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }
        String oldName = current.name();
        gm.leaveGroup(sp);
        src.sendSuccess(() -> Component.translatable("stcraft.command.group.left", oldName)
                .withStyle(ChatFormatting.YELLOW), false);
        return 1;
    }

    private static int disband(CommandSourceStack src, String rawName)
    {
        MinecraftServer server = src.getServer();
        ServerPlayer sp = src.getPlayer();
        String name = GroupManager.stripQuotes(rawName);
        GroupManager gm = GroupManager.get(server);
        PartyGroup target = gm.getByName(name);
        if (target == null) {
            src.sendFailure(Component.translatable("stcraft.command.group.not_found", name));
            return 0;
        }

        if (target.hasPlayer() && (sp == null || !sp.getUUID().equals(target.activePlayer())) && !src.hasPermission(2)) {
            String occ = target.activePlayerName().isBlank() ? "?" : target.activePlayerName();
            src.sendFailure(Component.translatable("stcraft.command.group.occupied", target.name(), occ));
            return 0;
        }

        String tavernGroupId = target.tavernGroupId();
        UUID notifyOther = target.activePlayer();
        gm.removeGroup(name);

        if (notifyOther != null && (sp == null || !notifyOther.equals(sp.getUUID()))) {
            ServerPlayer occupant = server.getPlayerList().getPlayer(notifyOther);
            if (occupant != null) {
                occupant.sendSystemMessage(Component.translatable("stcraft.command.group.disbanded", target.name())
                        .withStyle(ChatFormatting.YELLOW));
            }
        }

        TavernCommands.CLIENT.deleteGroup(tavernGroupId).whenComplete((v, err) -> server.execute(() -> {
            if (err != null) {
                STCraft.LOGGER.warn("Failed to delete group '{}' from Tavern: {}", tavernGroupId, err.toString());
            }
            src.sendSuccess(() -> Component.translatable("stcraft.command.group.disbanded", target.name())
                    .withStyle(ChatFormatting.YELLOW), false);
        }));
        return 1;
    }

    private static int invite(CommandSourceStack src, String rawCharacter)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup group = gm.getPlayerGroup(sp.getUUID());
        if (group == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }

        String wanted = GroupManager.stripQuotes(rawCharacter);
        if (wanted.isEmpty()) return 0;

        CompanionEntity liveMatch = findLiveCompanionByName(sp.server, wanted);
        if (liveMatch != null) {
            return addCharacterToGroup(src, sp, gm, group, liveMatch.getAvatar(), liveMatch.getName().getString());
        }

        TavernCommands.CLIENT.listCharacters().whenComplete((list, err) -> sp.server.execute(() -> {
            if (err != null) {
                src.sendFailure(Component.translatable("stcraft.chat.error", TavernException.of(err).component()));
                return;
            }
            PartyGroup current = gm.getPlayerGroup(sp.getUUID());
            if (current == null) {
                src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
                return;
            }
            TavernCharacter found = matchTavernCharacter(list, wanted);
            if (found == null) {
                src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
                return;
            }
            addCharacterToGroup(src, sp, gm, current, found.avatar(), found.name());
        }));
        return 1;
    }

    private static int addCharacterToGroup(
            CommandSourceStack src,
            ServerPlayer sp,
            GroupManager gm,
            PartyGroup group,
            String avatar,
            String displayName
    ) {
        group.addMember(avatar, displayName);
        gm.markDirty();
        GroupChatService.syncGroupWithTavern(sp.server, group, true)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    if (err != null) {
                        STCraft.LOGGER.warn("Tavern group sync delayed on invite: {}", err.toString());
                    }
                    src.sendSuccess(() -> Component.translatable("stcraft.command.group.invited",
                            displayName, group.name()).withStyle(ChatFormatting.GREEN), false);
                }));
        return 1;
    }

    private static int kick(CommandSourceStack src, String rawCharacter)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup group = gm.getPlayerGroup(sp.getUUID());
        if (group == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }

        String wanted = GroupManager.stripQuotes(rawCharacter);
        String avatar = group.findMemberAvatarByName(wanted);
        if (avatar == null) {
            src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
            return 0;
        }

        String displayName = group.displayNameOf(avatar);
        group.removeMember(avatar);
        gm.markDirty();

        GroupChatService.syncGroupWithTavern(sp.server, group, true)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    if (err != null) {
                        STCraft.LOGGER.warn("Tavern group sync delayed on kick: {}", err.toString());
                    }
                    src.sendSuccess(() -> Component.translatable("stcraft.command.group.kicked",
                            displayName, group.name()).withStyle(ChatFormatting.YELLOW), false);
                }));
        return 1;
    }

    private static int setMute(CommandSourceStack src, String rawCharacter, boolean mute)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup group = gm.getPlayerGroup(sp.getUUID());
        if (group == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }

        String wanted = GroupManager.stripQuotes(rawCharacter);
        String avatar = group.findMemberAvatarByName(wanted);
        if (avatar == null) {
            src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
            return 0;
        }

        String displayName = group.displayNameOf(avatar);
        if (mute) group.mute(avatar);
        else group.unmute(avatar);
        gm.markDirty();

        String okKey = mute ? "stcraft.command.group.muted" : "stcraft.command.group.unmuted";
        GroupChatService.syncGroupWithTavern(sp.server, group, true)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    if (err != null) {
                        STCraft.LOGGER.warn("Tavern group sync delayed on mute: {}", err.toString());
                    }
                    src.sendSuccess(() -> Component.translatable(okKey, displayName)
                            .withStyle(mute ? ChatFormatting.YELLOW : ChatFormatting.GREEN), false);
                }));
        return 1;
    }

    private static int toggleAuto(CommandSourceStack src, String modeArg)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        PartyGroup group = GroupManager.get(sp.server).getPlayerGroup(sp.getUUID());
        if (group == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }

        long now = sp.server.overworld().getGameTime();
        boolean enable;
        boolean radio = false;

        if (modeArg == null) {
            enable = !group.isAutoModeEnabled();
        } else if ("off".equalsIgnoreCase(modeArg)) {
            enable = false;
        } else if ("radio".equalsIgnoreCase(modeArg)) {
            enable = true;
            radio = true;
        } else {
            enable = true;
        }

        if (!enable) {
            group.setAutoMode(false, false, now);
            src.sendSuccess(() -> Component.translatable("stcraft.group.auto.off")
                    .withStyle(ChatFormatting.YELLOW), false);
            return 1;
        }

        boolean finalRadio = radio;
        GroupChatService.syncGroupWithTavern(sp.server, group, false)
                .exceptionally(e -> null)
                .whenComplete((v, err) -> sp.server.execute(() -> {
                    group.setAutoMode(true, finalRadio, sp.server.overworld().getGameTime());
                    src.sendSuccess(() -> Component.translatable("stcraft.group.auto.on", group.autoDelaySeconds())
                            .withStyle(ChatFormatting.GREEN), false);
                }));
        return 1;
    }

    private static int setAutoDelay(CommandSourceStack src, int seconds)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;

        GroupManager gm = GroupManager.get(sp.server);
        PartyGroup group = gm.getPlayerGroup(sp.getUUID());
        if (group == null) {
            src.sendFailure(Component.translatable("stcraft.group.not_in_group"));
            return 0;
        }

        group.setAutoDelaySeconds(seconds);
        if (group.isAutoModeEnabled()) {
            group.scheduleNextAutoTick(sp.server.overworld().getGameTime());
        }
        gm.markDirty();

        GroupChatService.syncGroupWithTavern(sp.server, group, true)
                .whenComplete((v, err) -> sp.server.execute(() ->
                        src.sendSuccess(() -> Component.translatable("stcraft.group.auto.on", group.autoDelaySeconds())
                                .withStyle(ChatFormatting.GREEN), false)));
        return 1;
    }

    private static int sendMessage(CommandSourceStack src, String message, boolean isRadio)
    {
        ServerPlayer sp = src.getPlayer();
        if (sp == null) return 0;
        GroupChatService.sendPlayerGroupMessage(sp, message, isRadio);
        return 1;
    }

    private static CompanionEntity findLiveCompanionByName(MinecraftServer server, String wanted)
    {
        CompanionEntity partial = null;
        boolean ambiguous = false;
        for (ServerLevel lvl : server.getAllLevels()) {
            for (Entity en : lvl.getAllEntities()) {
                if (!(en instanceof CompanionEntity c) || c.isDeadOrDying() || !c.isAlive() || c.getAvatar().isEmpty()) {
                    continue;
                }
                String n = c.getName().getString();
                if (n.equalsIgnoreCase(wanted)) return c;
                String first = n.split("\\s+", 2)[0];
                if (first.equalsIgnoreCase(wanted)) {
                    if (partial != null && !partial.getAvatar().equals(c.getAvatar())) ambiguous = true;
                    partial = c;
                }
            }
        }
        return ambiguous ? null : partial;
    }

    private static TavernCharacter matchTavernCharacter(List<TavernCharacter> list, String wanted)
    {
        for (TavernCharacter c : list) {
            if (c.name().equalsIgnoreCase(wanted) || c.avatar().equalsIgnoreCase(wanted)) return c;
        }
        TavernCharacter partial = null;
        for (TavernCharacter c : list) {
            String first = c.name().split("\\s+", 2)[0];
            if (first.equalsIgnoreCase(wanted)) {
                if (partial != null) return null;
                partial = c;
            }
        }
        return partial;
    }
}
