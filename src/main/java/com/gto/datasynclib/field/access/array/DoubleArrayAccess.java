package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class DoubleArrayAccess extends PrimitiveArrayAccess<double[]> {

    public DoubleArrayAccess(DataFieldDefinition<double[]> definition) {
        super(definition, 8);
    }

    @Override
    protected boolean equal(double[] a, double[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(double[] a, double[] b, int i) {
        return Double.doubleToLongBits(a[i]) != Double.doubleToLongBits(b[i]);
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, double[] value, int i) {
        data.writeDouble(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, double[] value, int i) {
        value[i] = data.readDouble();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, double @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createDoubleArray(instance);
    }

    @Override
    protected void doReadValue(double @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getDoubleArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}