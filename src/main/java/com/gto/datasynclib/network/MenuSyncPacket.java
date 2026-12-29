package com.gto.datasynclib.network;

import net.minecraft.network.FriendlyByteBuf;

/** The session distinguishes successive openings even when vanilla recycles container IDs. */
public record MenuSyncPacket(int containerId, long session, boolean initial, byte[] data) {
    public void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(containerId);
        buf.writeVarLong(session);
        buf.writeBoolean(initial);
        buf.writeByteArray(data);
    }

    public static MenuSyncPacket decode(FriendlyByteBuf buf) {
        return new MenuSyncPacket(buf.readVarInt(), buf.readVarLong(), buf.readBoolean(), buf.readByteArray());
    }
}
