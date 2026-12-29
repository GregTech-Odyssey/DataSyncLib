package com.gto.datasynclib.field.access;

import com.gto.datasynclib.DataFieldDefinition;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.datastream.codec.ByteBufCodecs;
import com.gto.datasynclib.datastream.codec.ValueOps;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.AbstractLongList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.NotNull;

/**
 * Synchronizes a FastUtil LongCollection (primitive long collection).
 * Change detection uses hashCode() comparison.
 * Data serialization uses LongArrayData.
 */
public final class LongCollectionAccess extends AbstractFieldAccess<LongCollection> {

    private static final boolean BATCH_LONG_SETS = Boolean.parseBoolean(System.getProperty("datasynclib.batchLongSets", "true"));
    // In structure sync benchmarks the bulk path first paid off at 64 entries on both fastutil versions.
    private static final int MIN_BATCH_SIZE = 64;

    private int hashCode;

    public LongCollectionAccess(DataFieldDefinition<LongCollection> definition) {
        super(definition);
    }

    @Override
    protected boolean hasChange(@NotNull LogicalSide side, @NotNull LongCollection instance, boolean autoDetectOnly) {
        var hashCode = instance.hashCode();
        if (hashCode != this.hashCode) {
            this.hashCode = hashCode;
            return true;
        }
        return false;
    }

    @Override
    protected void doWriteBuffer(@NotNull LogicalSide side, @NotNull LongCollection instance, @NotNull FriendlyByteBuf data, boolean writeAll) {
        data.writeVarInt(instance.size());
        instance.forEach(data::writeLong);
    }

    @Override
    protected void doReadBuffer(@NotNull LogicalSide side, @NotNull LongCollection instance, @NotNull FriendlyByteBuf data) {
        var length = data.readVarInt();
        if (length < 0 || length > data.readableBytes() / Long.BYTES) {
            throw new DecoderException("Invalid long collection size " + length + " with " + data.readableBytes() + " bytes remaining");
        }
        var batchSize = Math.min(length, ByteBufCodecs.MAX_INITIAL_COLLECTION_SIZE);
        var batch = BATCH_LONG_SETS && batchSize >= MIN_BATCH_SIZE && instance.getClass() == LongOpenHashSet.class && batchSize > instance.size();
        instance.clear();
        if (batch) {
            // Inserting in sender bucket order clusters keys during growth. addAll sizes the table
            // first, even on fastutil 8.5.9 where ensureCapacity is private. Only the exact set
            // implementation consumes this buffer view synchronously without retaining it.
            var values = data.readSlice(batchSize * Long.BYTES);
            instance.addAll(new AbstractLongList() {
                @Override
                public int size() {
                    return batchSize;
                }

                @Override
                public long getLong(int index) {
                    return values.getLong(index * Long.BYTES);
                }
            });
            length -= batchSize;
        }
        for (int i = 0; i < length; i++) {
            instance.add(data.readLong());
        }
    }

    @Override
    protected @NotNull Object doWriteValue(@NotNull Object source, @NotNull LongCollection instance, @NotNull ValueOps ops) {
        if (instance.isEmpty()) return ops.createNull();
        return ops.createLongArray(instance.toLongArray());
    }

    @Override
    protected void doReadValue(@NotNull LongCollection instance, @NotNull Object data, @NotNull ValueOps ops) {
        instance.clear();
        if (ops.isNull(data)) return;
        var array = ops.getLongArray(data);
        for (var element : array) {
            instance.add(element);
        }
    }
}
