package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class ByteArrayAccess extends PrimitiveArrayAccess<byte[]> {

    public ByteArrayAccess(DataFieldDefinition<byte[]> definition) {
        super(definition, 1);
    }

    @Override
    protected boolean equal(byte[] a, byte[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(byte[] a, byte[] b, int i) {
        return a[i] != b[i];
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, byte[] value, int i) {
        data.writeByte(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, byte[] value, int i) {
        value[i] = data.readByte();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, byte @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createByteArray(instance);
    }

    @Override
    protected void doReadValue(byte @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getByteArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}