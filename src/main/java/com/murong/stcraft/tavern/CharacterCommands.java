package com.murong.stcraft.tavern;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.murong.stcraft.STCraft;
import com.murong.stcraft.entity.CompanionEntity;
import com.murong.stcraft.entity.Graveyard;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

public final class CharacterCommands {
    private CharacterCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("character").requires(s -> s.hasPermission(2))
                .then(Commands.literal("list").executes(ctx -> list(ctx.getSource())))
                .then(Commands.literal("summon")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> summon(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("release")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> release(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("forget")
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> forget(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "name"))))));
    }

    private static int list(CommandSourceStack src) {
        TavernCommands.CLIENT.listCharacters().whenComplete((list, err) -> src.getServer().execute(() -> {
            if (err != null) { TavernCommands.fail(src, err); return; }
            String names = String.join(", ", list.stream().map(TavernCharacter::name).toList());
            src.sendSystemMessage(Component.translatable("stcraft.command.character.list", list.size(), names));
        }));
        return 1;
    }

    private static int summon(CommandSourceStack src, String name) {
        String wanted = name.trim();
        Vec3 pos = src.getPosition();
        float yaw = src.getRotation().y;
        TavernCommands.CLIENT.listCharacters().whenComplete((list, err) -> src.getServer().execute(() -> {
            if (err != null) { TavernCommands.fail(src, err); return; }
            var ch = list.stream().filter(c -> c.name().equalsIgnoreCase(wanted)).findFirst();
            if (ch.isEmpty()) {
                src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
                return;
            }

            // Шаг 3: в мире не может быть двух одинаковых персонажей
            String avatar = ch.get().avatar();
            String shown = ch.get().name();

            for (ServerLevel lvl : src.getServer().getAllLevels()) {
                for (Entity en : lvl.getAllEntities()) {
                    if (en instanceof CompanionEntity c && !c.isDeadOrDying() && avatar.equals(c.getAvatar())) {
                        src.sendFailure(Component.translatable("stcraft.command.character.exists",
                                shown, xyz(c.blockPosition()), lvl.dimension().location().toString()));
                        return;
                    }
                }
            }
            Graveyard g = Graveyard.get(src.getServer());
            if (g.waiting(avatar) != null) {
                src.sendFailure(Component.translatable("stcraft.command.character.respawning", shown));
                return;
            }
            Graveyard.Where w = g.whereIs(avatar);
            if (w != null) {
                src.sendFailure(Component.translatable("stcraft.command.character.unloaded",
                        shown, xyz(w.pos()), w.dim(), shown));
                return;
            }

            var level = src.getLevel();
            CompanionEntity e = STCraft.COMPANION.get().create(level);
            e.moveTo(pos.x, pos.y, pos.z, yaw, 0);
            e.bind(avatar, shown);
            level.addFreshEntity(e);
            g.register(avatar, e.getUUID(), level.dimension().location().toString(), e.blockPosition());
        }));
        return 1;
    }

    /** Админ-команда: освободить персонажа от сопровождения (например, если игрок ушёл с сервера). */
    private static int release(CommandSourceStack src, String name) {
        String wanted = name.trim();
        for (ServerLevel lvl : src.getServer().getAllLevels()) {
            for (Entity en : lvl.getAllEntities()) {
                if (en instanceof CompanionEntity c && !c.isDeadOrDying()
                        && c.getName().getString().equalsIgnoreCase(wanted)) {
                    c.release();
                    src.sendSystemMessage(Component.translatable("stcraft.command.character.released", c.getName()));
                    return 1;
                }
            }
        }
        src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
        return 0;
    }

    /** Запасной выход: забыть запись о персонаже, если он потерян (например, удалены файлы мира). */
    private static int forget(CommandSourceStack src, String name) {
        String wanted = name.trim();
        TavernCommands.CLIENT.listCharacters().whenComplete((list, err) -> src.getServer().execute(() -> {
            if (err != null) { TavernCommands.fail(src, err); return; }
            var ch = list.stream().filter(c -> c.name().equalsIgnoreCase(wanted)).findFirst();
            if (ch.isEmpty()) {
                src.sendFailure(Component.translatable("stcraft.command.character.not_found", wanted));
                return;
            }
            Graveyard.get(src.getServer()).forget(ch.get().avatar());
            src.sendSystemMessage(Component.translatable("stcraft.command.character.forgotten", ch.get().name()));
        }));
        return 1;
    }

    private static String xyz(BlockPos p) {
        return p.getX() + ", " + p.getY() + ", " + p.getZ();
    }
}