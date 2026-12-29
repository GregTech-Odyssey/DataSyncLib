package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class ShortArrayAccess extends PrimitiveArrayAccess<short[]> {

    public ShortArrayAccess(DataFieldDefinition<short[]> definition) {
        super(definition, 2);
    }

    @Override
    protected boolean equal(short[] a, short[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(short[] a, short[] b, int i) {
        return a[i] != b[i];
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, short[] value, int i) {
        data.writeShort(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, short[] value, int i) {
        value[i] = data.readShort();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, short @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createShortArray(instance);
    }

    @Override
    protected void doReadValue(short @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getShortArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}