package com.gto.datasynclib.test.lab;

import com.gto.datasynclib.annotations.SaveToDisk;
import com.gto.datasynclib.annotations.SyncToClient;
import com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity;
import com.gto.datasynclib.blockentity.SaveToItem;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/** A menu reads authoritative state independently of the block's own sync channel. */
public abstract class LabBlockEntity extends FieldDataHolderBlockEntity {
    private static final int[] EMPTY = new int[64];
    private final int mode;
    @SyncToClient @SaveToDisk private boolean running;

    private LabBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, int mode) {
        super(type, pos, state);
        this.mode = mode;
    }

    public final int mode() { return mode; }
    public final boolean running() { return running; }
    public abstract int value();
    protected abstract void setValue(int value);
    public int[] cells() { return EMPTY; }

    public final void act(int action, int index) {
        if (level == null || level.isClientSide || isRemoved()) return;
        switch (action) {
            case 1 -> {
                if (mode == 1) {
                    if (index < 0 || index >= cells().length) return;
                    cells()[index]++;
                }
                setValue(value() + 1);
            }
            case 2 -> running = !running;
            case 3 -> {
                running = false;
                setValue(0);
                if (mode == 1) Arrays.fill(cells(), 0);
            }
            case 4 -> {
                markFieldsForSync("value", "running");
                if (mode == 1) markFieldsForSync("cells");
                return;
            }
            default -> { return; }
        }
        markSaveDirty();
    }

    public static final class Counter extends LabBlockEntity {
        @SyncToClient @SaveToDisk private int value;
        public Counter(BlockPos pos, BlockState state) { super(LabContent.COUNTER.type.get(), pos, state, 0); }
        @Override public int value() { return value; }
        @Override protected void setValue(int n) { value = n; }
    }

    public static final class Matrix extends LabBlockEntity {
        @SyncToClient @SaveToDisk private int value;
        @SyncToClient @SaveToDisk private final int[] cells = new int[64];
        public Matrix(BlockPos pos, BlockState state) { super(LabContent.MATRIX.type.get(), pos, state, 1); }
        @Override public int value() { return value; }
        @Override protected void setValue(int n) { value = n; }
        @Override public int[] cells() { return cells; }
    }

    public static final class Archive extends LabBlockEntity {
        @SaveToItem @SaveToDisk @SyncToClient(autoDetect = false) private int value;
        public Archive(BlockPos pos, BlockState state) { super(LabContent.ARCHIVE.type.get(), pos, state, 2); }
        @Override public int value() { return value; }
        @Override protected void setValue(int n) { value = n; }
    }
}
