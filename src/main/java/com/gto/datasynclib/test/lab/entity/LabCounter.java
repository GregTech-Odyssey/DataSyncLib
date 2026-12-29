package com.gto.datasynclib.test.lab.entity;

import com.gto.datasynclib.annotations.SaveToDisk;
import com.gto.datasynclib.annotations.SyncToClient;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;

public final class LabCounter extends LabEntity {
    @SaveToDisk
    @SyncToClient
    private int count;

    public LabCounter(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    void activate(boolean sneaking) {
        count = sneaking ? 0 : count + 1;
    }

    int count() {
        return count;
    }
}
