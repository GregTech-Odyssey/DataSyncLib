package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.field.access.AbstractFieldAccess;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Array;
import java.util.BitSet;

/**
 * Protocol 4: VarInt length, VarInt count, then either all values (count zero)
 * or count strictly ascending VarInt index/value pairs. The receiver owns the array.
 * Only a completed broadcast advances the independent, reusable content snapshot.
 */
abstract class PrimitiveArrayAccess<T> extends AbstractFieldAccess<T> {
    private T baseline;
    private T staging;
    private boolean manual;
    private BitSet observed;
    private final int minimumWidth;

    PrimitiveArrayAccess(DataFieldDefinition<T> definition, int minimumWidth) {
        super(definition);
        this.minimumWidth = minimumWidth;
    }

    @Override
    public boolean mustDetect() {
        return true;
    }

    protected abstract boolean equal(T a, T b);
    protected abstract boolean differs(T a, T b, int i);
    protected abstract void writeElement(FriendlyByteBuf data, T value, int i);
    protected abstract void readElement(FriendlyByteBuf data, T value, int i);

    @Override
    public final void markAsChanged(@NotNull Object source) {
        manual = changed = true;
    }

    @Override
    public final void clearChanged(@NotNull Object source) {
        manual = changed = false;
    }

    @Override
    public final boolean detectChange(@NotNull LogicalSide side, @NotNull Object source, boolean autoDetectOnly) {
        T value = getInstance(source);
        if (definition.skipSync(side, source, value)) return false;
        // Keep automatic detection separate from an explicit request for a full frame.
        if (instance != value || (value != null && hasChange(side, value, autoDetectOnly))) changed = true;
        if (value == null) {
            instance = null;
            baseline = null;
        }
        return changed;
    }

    @Override
    protected final boolean hasChange(@NotNull LogicalSide side, @NotNull T value, boolean autoDetectOnly) {
        return (observed != null && !observed.isEmpty()) || !equal(baseline, value);
    }

    @Override
    public final void writeSnapshot(@NotNull LogicalSide side, @NotNull Object source, @NotNull FriendlyByteBuf data) {
        if (definition.instanceAsValue) {
            super.writeSnapshot(side, source, data);
            return;
        }
        T value = getInstance(source);
        if (value == null) return;
        int length = Array.getLength(value);
        value = stage(value, length);
        writeFull(data, value, length);
        // A new observer may see a temporary edit that reverts before the next broadcast.
        if (baseline != null && Array.getLength(baseline) == length && !equal(baseline, value)) {
            if (observed == null) observed = new BitSet(length);
            for (int i = 0; i < length; i++) {
                if (differs(baseline, value, i)) observed.set(i);
            }
        }
    }

    private boolean pending(T value, int i) {
        return (observed != null && observed.get(i)) || differs(baseline, value, i);
    }

    private static int varIntSize(int value) {
        return (Integer.SIZE - Integer.numberOfLeadingZeros(value | 1) + 6) / 7;
    }

    private int deltaCount(T value, int length) {
        int count = 0;
        long indexBytes = 0;
        for (int i = 0; i < length; i++) {
            if (!pending(value, i)) continue;
            indexBytes += varIntSize(i);
            // Changed values cost the same in both modes. Bound the savings on omitted values.
            if (++count > length / 2 || indexBytes + varIntSize(count) - 1 >= (long) (length - count) * minimumWidth) return 0;
        }
        return count;
    }

    private void writeFull(FriendlyByteBuf data, T value, int length) {
        data.writeVarInt(length);
        data.writeVarInt(0);
        for (int i = 0; i < length; i++) writeElement(data, value, i);
    }

    @Override
    protected final synchronized void doWriteBuffer(@NotNull LogicalSide side, @NotNull T value, @NotNull FriendlyByteBuf data, boolean writeAll) {
        int length = Array.getLength(value);
        T live = value;
        value = stage(live, length);
        boolean resize = baseline == null || Array.getLength(baseline) != length;
        // Multiple client writers do not share an authoritative broadcast baseline.
        boolean allowDelta = side == LogicalSide.SERVER && !definition.isSyncToServer
                && !writeAll && !manual && !resize && instance == live && !definition.instanceAsValue;
        int count = allowDelta ? deltaCount(value, length) : 0;
        if (count == 0) {
            writeFull(data, value, length);
        } else {
            data.writeVarInt(length);
            data.writeVarInt(count);
            for (int i = 0; i < length; i++) {
                if (!pending(value, i)) continue;
                data.writeVarInt(i);
                writeElement(data, value, i);
            }
        }
        staging = baseline;
        baseline = value;
        instance = live;
        if (observed != null) observed.clear();
    }

    @SuppressWarnings("unchecked")
    private T stage(T value, int length) {
        // Freeze both passes even if the application edits its array during async serialization.
        if (staging == null || Array.getLength(staging) != length) {
            staging = (T) Array.newInstance(value.getClass().getComponentType(), length);
        }
        System.arraycopy(value, 0, staging, 0, length);
        return staging;
    }

    @Override
    protected final void doReadBuffer(@NotNull LogicalSide side, @NotNull T value, @NotNull FriendlyByteBuf data) {
        int length = data.readVarInt();
        if (length != Array.getLength(value)) throw new IllegalArgumentException("Primitive array length mismatch: " + length);
        int count = data.readVarInt();
        if (count < 0 || count > length) throw new IllegalArgumentException("Invalid primitive delta count: " + count);
        if (count == 0) {
            for (int i = 0; i < length; i++) readElement(data, value, i);
            return;
        }
        int previous = -1;
        for (int n = 0; n < count; n++) {
            int index = data.readVarInt();
            if (index <= previous || index >= length) throw new IllegalArgumentException("Invalid primitive delta index: " + index);
            readElement(data, value, index);
            previous = index;
        }
    }
}
