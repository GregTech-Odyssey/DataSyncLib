package com.gto.datasynclib.field.access;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.DataSyncCodec;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Synchronizes a generic java.util.Collection with element-level codec support.
 * Ordered lists also compare their contents against the last broadcast.
 * Each element is individually encoded/decoded with null support.
 */

public final class CollectionAccess<E> extends AbstractFieldAccess<Collection> {

    private final DataSyncCodec<E> elementCodec;
    private int hashCode;
    private Object[] lastList;
    private boolean observedChange;

    @SuppressWarnings("unchecked")
    public CollectionAccess(DataFieldDefinition<Collection> definition) {
        super(definition);
        if (definition.genericCodecs.length == 0) throw new IllegalArgumentException("Collection type not found");
        this.elementCodec = (DataSyncCodec<E>) definition.genericCodecs[0];
        if (this.elementCodec == null)
            throw new IllegalArgumentException("Codec not found for type " + definition.genericType[0]);
    }

    @Override
    protected boolean hasChange(@NotNull LogicalSide side, @NotNull Collection instance, boolean autoDetectOnly) {
        if (instance instanceof List<?> list) return observedChange || differs(list);
        var hashCode = instance.hashCode();
        if (hashCode != this.hashCode) {
            this.hashCode = hashCode;
            return true;
        }
        return false;
    }

    private boolean differs(List<?> list) {
        if (lastList == null || lastList.length != list.size() || hashCode != list.hashCode()) return true;
        int i = 0;
        for (var value : list) {
            if (!Objects.deepEquals(value, lastList[i++])) return true;
        }
        return false;
    }

    @Override
    public void writeSnapshot(@NotNull LogicalSide side, @NotNull Object source, @NotNull FriendlyByteBuf data) {
        var value = getInstance(source);
        if (definition.instanceAsValue) {
            super.writeSnapshot(side, source, data);
        } else if (value != null) {
            writeElements(value, data);
        }
        // A joining observer can see a temporary edit that reverts before the next broadcast.
        if (value instanceof List<?> list && differs(list)) observedChange = true;
    }

    @Override
    protected void doWriteBuffer(@NotNull LogicalSide side, @NotNull Collection instance, @NotNull FriendlyByteBuf data, boolean writeAll) {
        writeElements(instance, data);
        if (instance instanceof List<?> list) {
            hashCode = list.hashCode();
            if (lastList == null || lastList.length != list.size()) lastList = new Object[list.size()];
            int i = 0;
            for (var value : list) {
                if (value != null && value.getClass().isArray()) {
                    int length = Array.getLength(value);
                    Object copy = lastList[i];
                    if (copy == null || copy.getClass() != value.getClass() || Array.getLength(copy) != length) {
                        copy = Array.newInstance(value.getClass().getComponentType(), length);
                    }
                    System.arraycopy(value, 0, copy, 0, length);
                    lastList[i++] = copy;
                } else {
                    lastList[i++] = value;
                }
            }
        } else {
            lastList = null;
        }
        observedChange = false;
    }

    private void writeElements(Collection instance, FriendlyByteBuf data) {
        data.writeVarInt(instance.size());
        instance.forEach(element -> {
            if (element == null) {
                data.writeBoolean(false);
            } else {
                data.writeBoolean(true);
                elementCodec.streamWriter.encode(data, (E) element);
            }
        });
    }

    @Override
    protected void doReadBuffer(@NotNull LogicalSide side, @NotNull Collection instance, @NotNull FriendlyByteBuf data) {
        var length = data.readVarInt();
        instance.clear();
        for (int i = 0; i < length; i++) {
            if (data.readBoolean()) {
                instance.add(elementCodec.streamReader.decode(data));
            } else {
                instance.add(null);
            }
        }
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, @NotNull Collection instance, @NotNull ValueOps ops) {
        if (instance.isEmpty()) return ops.createNull();
        var list = new ArrayList<>(instance.size());
        instance.forEach(element -> list.add(ops.isNull(element) ? ops.createNull() : elementCodec.encode(ops, (E) element)));
        return ops.createList(list);
    }

    @Override
    protected void doReadValue(@NotNull Collection instance, @NotNull Object data, @NotNull ValueOps ops) {
        // an empty container was stored as the null value, which is a missing payload, not a failure
        if (ops.isNull(data)) return;
        var list = ops.getList(data);
        instance.clear();
        for (var element : list) {
            instance.add(ops.isNull(element) ? null : elementCodec.decode(ops, element));
        }
    }
}
