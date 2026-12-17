package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record SkinDataPayload(String skin, byte[] data) implements CustomPacketPayload
{
    public static final Type<SkinDataPayload> TYPE = new Type<>(STCraft.id("skin_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SkinDataPayload> CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeUtf(p.skin(), 64);
                        buf.writeByteArray(p.data());
                    },
                    buf -> new SkinDataPayload(buf.readUtf(64), buf.readByteArray(SetSkinPayload.MAX_SKIN_BYTES)));

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}