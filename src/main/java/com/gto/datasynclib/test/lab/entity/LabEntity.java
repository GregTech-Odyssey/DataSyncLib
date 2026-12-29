package com.gto.datasynclib.test.lab.entity;

import com.gto.datasynclib.entity.FieldDataHolderEntity;
import com.gto.datasynclib.network.DataSyncNetwork;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

abstract class LabEntity extends FieldDataHolderEntity {
    LabEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (!level().isClientSide()) {
            activate(player.isShiftKeyDown());
            DataSyncNetwork.syncEntityToClient(this);
        }
        return InteractionResult.sidedSuccess(level().isClientSide());
    }

    abstract void activate(boolean sneaking);
}
