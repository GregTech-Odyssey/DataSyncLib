package com.gto.datasynclib.test.lab.entity;

import com.gto.datasynclib.annotations.SaveToDisk;
import com.gto.datasynclib.annotations.SyncToClient;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;

public final class LabRotor extends LabEntity {
    @SaveToDisk
    @SyncToClient
    private int speed = 1;

    @SaveToDisk
    @SyncToClient
    private boolean reversed;

    public LabRotor(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    void activate(boolean sneaking) {
        if (sneaking) reversed = !reversed;
        else speed = (speed + 1) % 4;
    }

    int speed() {
        return reversed ? -speed : speed;
    }

    boolean reversed() {
        return reversed;
    }
}
