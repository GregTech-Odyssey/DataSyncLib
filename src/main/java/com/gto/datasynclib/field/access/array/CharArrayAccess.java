package com.gto.datasynclib.field.access.array;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/** In-place primitive array synchronization with native array persistence. */
public final class CharArrayAccess extends PrimitiveArrayAccess<char[]> {

    public CharArrayAccess(DataFieldDefinition<char[]> definition) {
        super(definition, 2);
    }

    @Override
    protected boolean equal(char[] a, char[] b) {
        return Arrays.equals(a, b);
    }

    @Override
    protected boolean differs(char[] a, char[] b, int i) {
        return a[i] != b[i];
    }

    @Override
    protected void writeElement(FriendlyByteBuf data, char[] value, int i) {
        data.writeChar(value[i]);
    }

    @Override
    protected void readElement(FriendlyByteBuf data, char[] value, int i) {
        value[i] = data.readChar();
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, char @NotNull [] instance, @NotNull ValueOps ops) {
        if (definition.hasDefaultValue() && Arrays.equals(instance, definition.getDefaultValue(source)))
            return NOT_PERSISTED;
        if (instance.length == 0) return ops.createNull();
        return ops.createCharArray(instance);
    }

    @Override
    protected void doReadValue(char @NotNull [] instance, @NotNull Object data, @NotNull ValueOps ops) {
        if (ops.isNull(data)) return;
        var array = ops.getCharArray(data);
        System.arraycopy(array, 0, instance, 0, Math.min(array.length, instance.length));
    }
}