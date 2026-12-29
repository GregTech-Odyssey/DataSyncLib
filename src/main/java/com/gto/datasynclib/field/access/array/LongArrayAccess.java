package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class LongArrayAccess extends PrimitiveArrayAccess<long[]> {

    public LongArrayAccess(DataFieldDefinition<long[]> definition) {
        super(definition, 1);
    }

    @Override
    protected boolean equal(long[] a, long[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(long[] a, long[] b, int i) {
        return a[i] != b[i];
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, long[] value, int i) {
        data.writeVarLong(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, long[] value, int i) {
        value[i] = data.readVarLong();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, long @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createLongArray(instance);
    }

    @Override
    protected void doReadValue(long @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getLongArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}