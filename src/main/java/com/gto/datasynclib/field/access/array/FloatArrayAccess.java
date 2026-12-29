package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class FloatArrayAccess extends PrimitiveArrayAccess<float[]> {

    public FloatArrayAccess(DataFieldDefinition<float[]> definition) {
        super(definition, 4);
    }

    @Override
    protected boolean equal(float[] a, float[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(float[] a, float[] b, int i) {
        return Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i]);
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, float[] value, int i) {
        data.writeFloat(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, float[] value, int i) {
        value[i] = data.readFloat();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, float @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createFloatArray(instance);
    }

    @Override
    protected void doReadValue(float @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getFloatArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}