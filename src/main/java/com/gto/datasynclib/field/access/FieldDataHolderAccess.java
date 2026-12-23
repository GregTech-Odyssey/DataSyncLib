package com.gto.datasynclib.field.access;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.util.ByteBufUtil;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

/**
 * Accessor for IFieldDataHolder implementations.
 * Delegates all synchronization and persistence to the holder's own FieldDataManager.
 * Overrides mustDetect() to return true for mandatory change detection.
 */
public final class FieldDataHolderAccess extends AbstractFieldAccess<IFieldDataHolder> {

    public FieldDataHolderAccess(DataFieldDefinition<IFieldDataHolder> definition) {
        super(definition);
    }

    @Override
    public boolean mustDetect() {
        return true;
    }

    @Override
    public void markAsChanged(@NotNull Object source) {
        changed = true;
        var instance = getInstance(source);
        if (instance == null) return;
        instance.getFieldDataManager().markAsChanged();
    }

    @Override
    public void clearChanged(@NotNull Object source) {
        super.clearChanged(source);
        var instance = getInstance(source);
        if (instance == null) return;
        instance.getFieldDataManager().clearChanged();
    }

    @Override
    public boolean isChanged(@NotNull Object source) {
        var instance = getInstance(source);
        if (instance == null) return changed;
        return changed || instance.getFieldDataManager().isChanged();
    }

    @Override
    protected boolean hasChange(@NotNull LogicalSide side, @NotNull IFieldDataHolder instance, boolean autoDetectOnly) {
        return instance.getFieldDataManager().updateFieldDirtyFlags(side, autoDetectOnly);
    }

    @Override
    protected void doWriteBuffer(@NotNull LogicalSide side, @NotNull IFieldDataHolder instance, @NotNull FriendlyByteBuf data, boolean writeAll) {
        ByteBufUtil.writeBigPayload(data, buf -> instance.getFieldDataManager().writeToNetworkBuffer(side, buf, writeAll, true));
    }

    @Override
    protected void doReadBuffer(@NotNull LogicalSide side, @NotNull IFieldDataHolder instance, @NotNull FriendlyByteBuf data) {
        ByteBufUtil.readBigPayload(ByteBufUtil.FRIENDLY_BYTE_BUF_WRAPPER, data, buf -> instance.getFieldDataManager().readFromNetworkBuffer(side, buf));
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, @NotNull IFieldDataHolder instance, @NotNull ValueOps ops) {
        return instance.getFieldDataManager().writeToValue(ops);
    }

    @Override
    protected void doReadValue(@NotNull IFieldDataHolder instance, @NotNull Object data, @NotNull ValueOps ops) {
        instance.getFieldDataManager().readFromValue(data, ops);
    }
}
