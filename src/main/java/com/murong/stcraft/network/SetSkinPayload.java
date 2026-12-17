package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import com.murong.stcraft.entity.CompanionEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.regex.Pattern;

public record SetSkinPayload(int entityId, String skin, byte[] skinData, boolean slim, boolean child,
                             boolean invulnerable, boolean attackMobs, boolean respawn, int affinity) implements CustomPacketPayload
{
    public static final Type<SetSkinPayload> TYPE = new Type<>(STCraft.id("set_skin"));

    /** Пакет клиент -> сервер не может быть больше 32 КБ, поэтому скин ограничен 30 КБ. */
    public static final int MAX_SKIN_BYTES = 30_000;

    /** Имя скина на сервере: SHA-1 содержимого + .png. */
    public static final Pattern HASHED = Pattern.compile("[0-9a-f]{40}\\.png");

    public static final StreamCodec<RegistryFriendlyByteBuf, SetSkinPayload> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeVarInt(payload.entityId());
                        buf.writeUtf(payload.skin(), 64);
                        buf.writeByteArray(payload.skinData());
                        buf.writeBoolean(payload.slim());
                        buf.writeBoolean(payload.child());
                        buf.writeBoolean(payload.invulnerable());
                        buf.writeBoolean(payload.attackMobs());
                        buf.writeBoolean(payload.respawn());
                        buf.writeVarInt(payload.affinity());
                    },
                    buf -> new SetSkinPayload(
                            buf.readVarInt(),
                            buf.readUtf(64),
                            buf.readByteArray(MAX_SKIN_BYTES),
                            buf.readBoolean(),
                            buf.readBoolean(),
                            buf.readBoolean(),
                            buf.readBoolean(),
                            buf.readBoolean(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static void handle(SetSkinPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            if (!CompanionEntity.canEdit(player)) return;   // то же условие, что у кнопки на клиенте
            Entity e = player.level().getEntity(p.entityId());
            if (!(e instanceof CompanionEntity c) || c.distanceToSqr(player) > 64) return;

            MinecraftServer server = player.getServer();
            String skin = c.getSkinSource();
            String skinName = c.getSkinName();
            if (p.skinData().length > 0) {
                String stored = server == null ? null : store(server, p.skinData());
                if (stored != null) {
                    skin = stored;
                    skinName = p.skin(); // вместе с байтами клиент присылает название файла
                }
                else player.sendSystemMessage(Component.translatable("stcraft.settings.skin_rejected").withStyle(ChatFormatting.RED));
            } else if (p.skin().isEmpty() || p.skin().equals(skin)
                    || (server != null && HASHED.matcher(p.skin()).matches()
                    && Files.isRegularFile(skinDir(server).resolve(p.skin())))) {
                if (!p.skin().equals(skin)) skinName = "";
                skin = p.skin();
            }

            c.setSkinSource(skin);
            c.setSkinName(skinName);
            c.setSlim(p.slim());
            c.setChild(p.child());
            c.setFriendlyInvulnerable(p.invulnerable());
            c.setAttackMobs(p.attackMobs());
            c.setRespawnEnabled(p.respawn());
            c.setAffinity(player, p.affinity());
        });
    }

    private static Path skinDir(MinecraftServer s) {
        return s.getWorldPath(LevelResource.ROOT).resolve("stcraft_skins");
    }

    /** Проверяет PNG 64x64 и сохраняет в папке мира. Возвращает имя "<sha1>.png" или null. */
    private static String store(MinecraftServer s, byte[] png) {
        if (png.length == 0 || png.length > MAX_SKIN_BYTES) return null;
        if (png.length < 8 || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') return null;
        try {
            // размеры читаем из заголовка, не раскодируя картинку целиком (защита от PNG-бомб)
            try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(png))) {
                Iterator<ImageReader> it = ImageIO.getImageReaders(in);
                if (!it.hasNext()) return null;
                ImageReader r = it.next();
                try {
                    r.setInput(in);
                    if (r.getWidth(0) != 64 || r.getHeight(0) != 64) return null;
                } finally {
                    r.dispose();
                }
            }
            String name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(png)) + ".png";
            Path dir = skinDir(s);
            Files.createDirectories(dir);
            Path f = dir.resolve(name);
            if (!Files.exists(f)) Files.write(f, png);
            return name;
        } catch (Exception e) {
            STCraft.LOGGER.warn("Skin rejected: {}", e.toString());
            return null;
        }
    }

    /** Для SkinRequestPayload: байты сохранённого скина или null. */
    public static byte[] read(MinecraftServer s, String name) {
        if (!HASHED.matcher(name).matches()) return null;
        try {
            Path f = skinDir(s).resolve(name);
            return Files.isRegularFile(f) ? Files.readAllBytes(f) : null;
        } catch (IOException e) {
            return null;
        }
    }
}