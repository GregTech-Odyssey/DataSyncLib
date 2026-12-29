package com.gto.datasynclib.menu;

import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.LazyFieldDataManager;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.network.MenuSyncPacket;
import com.gto.datasynclib.util.ByteBufUtil;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicLong;

/** One instance per viewer. Forge player ticks drive field sync alongside vanilla slots. */
public abstract class FieldDataHolderMenu extends AbstractContainerMenu implements IFieldDataHolder {
    private static final AtomicLong NEXT_SESSION = new AtomicLong();
    private final LazyFieldDataManager fields = new LazyFieldDataManager(this);
    private long session;
    private boolean closed;

    protected FieldDataHolderMenu(@Nullable MenuType<?> type, int containerId) {
        super(type, containerId);
    }

    @Override
    public FieldDataManager getFieldDataManager() {
        return fields.get();
    }

    @Override
    public void removed(Player player) {
        closed = true;
        super.removed(player);
    }

    /** Called on the owning game thread. An empty initial frame also opens C2S-only menus. */
    @Nullable
    public final MenuSyncPacket collectMenuSync(LogicalSide sender) {
        if (closed || (sender == LogicalSide.CLIENT && session == 0)) return null;
        var manager = getFieldDataManager();
        boolean initial = session == 0;
        if (!initial && (!manager.hasSyncFields(sender) || !manager.updateFieldDirtyFlags(sender, true))) return null;
        byte[] bytes = ByteBufUtil.writeToBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER,
                buf -> manager.writeToNetworkBuffer(sender, buf, initial));
        if (initial) session = NEXT_SESSION.incrementAndGet();
        return new MenuSyncPacket(containerId, session, initial, bytes);
    }

    /** The network handler resolves the player's current menu before calling this method. */
    public final boolean applyMenuSync(LogicalSide receiver, MenuSyncPacket packet) {
        if (closed || packet.containerId() != containerId || packet.session() == 0) return false;
        if (packet.initial()) {
            if (receiver != LogicalSide.CLIENT || session != 0) return false;
        } else if (packet.session() != session) return false;
        ByteBufUtil.readFromBytes(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, packet.data(),
                buf -> getFieldDataManager().readFromNetworkBuffer(receiver, buf));
        if (packet.initial()) session = packet.session();
        return true;
    }
}
