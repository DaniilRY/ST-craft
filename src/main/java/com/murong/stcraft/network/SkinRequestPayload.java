package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record SkinRequestPayload(String skin) implements CustomPacketPayload
{
    public static final Type<SkinRequestPayload> TYPE = new Type<>(STCraft.id("skin_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SkinRequestPayload> CODEC =
            StreamCodec.of(
                    (buf, p) -> buf.writeUtf(p.skin(), 64),
                    buf -> new SkinRequestPayload(buf.readUtf(64)));

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public static void handle(SkinRequestPayload p, IPayloadContext ctx)
    {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer sp) || sp.getServer() == null) return;
            byte[] data = SetSkinPayload.read(sp.getServer(), p.skin());
            if (data != null) PacketDistributor.sendToPlayer(sp, new SkinDataPayload(p.skin(), data));
        });
    }
}