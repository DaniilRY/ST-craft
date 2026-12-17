package com.murong.stcraft.network;

import com.murong.stcraft.STCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Отношение персонажа к игроку, для кружка в окне чата. */
public record AffinityPayload(int entityId, int value) implements CustomPacketPayload {
    public static final Type<AffinityPayload> TYPE = new Type<>(STCraft.id("affinity"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AffinityPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AffinityPayload::entityId,
            ByteBufCodecs.VAR_INT, AffinityPayload::value,
            AffinityPayload::new);

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
