package com.gto.datasynclib.test.lab;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.annotations.SyncToClient;
import com.gto.datasynclib.annotations.SyncToServer;
import com.gto.datasynclib.menu.FieldDataHolderMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import java.util.ArrayDeque;

public final class LabMenu extends FieldDataHolderMenu {
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(ForgeRegistries.MENU_TYPES, DataSyncLib.MOD_ID);
    static final RegistryObject<MenuType<LabMenu>> TYPE = MENUS.register("lab", () ->
            IForgeMenuType.create((id, inventory, data) -> new LabMenu(id, inventory, data.readBlockPos())));

    public static void register(IEventBus bus) {
        MENUS.register(bus);
    }

    private final Player owner;
    private final BlockPos pos;
    private final LabBlockEntity target;
    @SyncToClient int mode = -1;
    @SyncToClient int value;
    @SyncToClient boolean running;
    @SyncToClient final int[] cells = new int[64];
    @SyncToClient int accepted;

    // One atomic field: sequence | action byte | index byte. Zero is never an operation.
    @SyncToServer(autoDetect = false, listener = "receiveRequest")
    private long request;
    private final ArrayDeque<Integer> pending = new ArrayDeque<>();
    private int sent;

    public LabMenu(int id, Inventory inventory, BlockPos pos) {
        super(TYPE.get(), id);
        owner = inventory.player;
        this.pos = pos.immutable();
        target = localEntity();
        if (!owner.level().isClientSide && target != null) snapshot();
    }

    LabBlockEntity localEntity() {
        return owner.level().hasChunkAt(pos) && owner.level().getBlockEntity(pos) instanceof LabBlockEntity lab ? lab : null;
    }

    private void snapshot() {
        mode = target.mode();
        value = target.value();
        running = target.running();
        if (mode == 1) System.arraycopy(target.cells(), 0, cells, 0, cells.length);
    }

    @Override
    public void broadcastChanges() {
        if (!owner.level().isClientSide && stillValid(owner)) snapshot();
        super.broadcastChanges();
    }

    @Override
    public boolean stillValid(Player player) {
        return player == owner && player.isAlive() && player.distanceToSqr(Vec3.atCenterOf(pos)) <= 64
                && target != null && !target.isRemoved() && localEntity() == target;
    }

    void submit(int action, int index) {
        if (mode < 0 || pending.size() >= 32) return;
        pending.addLast(action << 8 | index);
        flushRequest();
    }

    // Wait for the previous acknowledgement so same-tick clicks cannot overwrite each other.
    void flushRequest() {
        if (sent != accepted || pending.isEmpty()) return;
        request = ((long) ++sent << 16) | pending.removeFirst();
        markFieldsForSync("request");
    }

    public void receiveRequest(long next, long previous) {
        if (owner.level().isClientSide || owner.containerMenu != this || !stillValid(owner) || owner.isSpectator()) return;
        int action = (int) (next >>> 8) & 255;
        int index = (int) next & 255;
        if (next <= 0 || (next >>> 16) != (long) accepted + 1 || action < 1 || action > 4) return;
        if (action == 2 && target.mode() == 2) return;
        int maxIndex = action == 1 && target.mode() == 1 ? 63 : 0;
        if (index > maxIndex) return;
        target.act(action, index);
        accepted++;
        snapshot();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int slot) {
        return ItemStack.EMPTY;
    }
}
