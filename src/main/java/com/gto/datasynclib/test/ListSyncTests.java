package com.gto.datasynclib.test;

import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.annotations.Access;
import com.gto.datasynclib.annotations.SyncToClient;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class ListSyncTests {
    private ListSyncTests() {}

    static final class Holder implements IFieldDataHolder {
        @SyncToClient @Access List<Integer> values = new ArrayList<>();
        @SyncToClient @Access final IntList ints = new IntArrayList();
        @SyncToClient @Access final LongList longs = new LongArrayList();
        @SyncToClient @Access final Set<Integer> set = new HashSet<>();
        @SyncToClient @Access final List<int[]> mutable = new ArrayList<>();
        final FieldDataManager manager = new FieldDataManager(this);

        @Override
        public FieldDataManager getFieldDataManager() {
            return manager;
        }
    }

    private static void check(boolean result, String description) {
        if (!result) throw new AssertionError("List sync: " + description);
    }

    private static int send(Holder from, Holder to, boolean snapshot) {
        var data = new FriendlyByteBuf(Unpooled.buffer());
        try {
            if (snapshot) from.manager.writeNetworkSnapshot(LogicalSide.SERVER, data);
            else {
                check(from.manager.updateFieldDirtyFlags(LogicalSide.SERVER, true), "missing change");
                from.manager.writeToNetworkBuffer(LogicalSide.SERVER, data, false);
            }
            int bytes = data.readableBytes();
            to.manager.readFromNetworkBuffer(LogicalSide.CLIENT, data);
            check(!data.isReadable(), "unconsumed bytes");
            check(from.values.equals(to.values) && from.ints.equals(to.ints) && from.longs.equals(to.longs)
                    && from.set.equals(to.set), "round trip");
            if (!snapshot) check(!from.manager.updateFieldDirtyFlags(LogicalSide.SERVER, true), "unstable baseline");
            return bytes;
        } finally {
            data.release();
        }
    }

    static final class Bidirectional implements IFieldDataHolder {
        @SyncToClient @com.gto.datasynclib.annotations.SyncToServer final int[] array = new int[128];
        @SyncToClient @com.gto.datasynclib.annotations.SyncToServer final IntList list = new IntArrayList(new int[128]);
        final FieldDataManager manager = new FieldDataManager(this);
        @Override public FieldDataManager getFieldDataManager() { return manager; }
    }

    private static void checkBidirectional(LogicalSide from, LogicalSide to) {
        var src = new Bidirectional();
        var dst = new Bidirectional();
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            src.manager.writeToNetworkBuffer(from, buf, true);
            dst.manager.readFromNetworkBuffer(to, buf);
            dst.array[4] = 9;
            dst.list.set(4, 9);
            src.array[5] = 3;
            src.list.set(5, 3);
            check(src.manager.updateFieldDirtyFlags(from, true), "bidirectional change");
            src.manager.writeToNetworkBuffer(from, buf, false);
            dst.manager.readFromNetworkBuffer(to, buf);
            check(java.util.Arrays.equals(src.array, dst.array) && src.list.equals(dst.list), "independent baselines");
        } finally {
            buf.release();
        }
    }

    private static void checkReceiverResize() {
        var src = new Holder();
        var dst = new Holder();
        for (int i = 0; i < 128; i++) {
            src.values.add(i + 1);
            src.ints.add(i + 2);
            src.longs.add(i + 3);
        }
        send(src, dst, false);
        var original = dst.values;
        for (int i = 0; i < 3; i++) {
            dst.values.remove(0);
            dst.ints.clear();
            dst.longs.add(0, -1L);
            src.values.set(127 - i, null);
            src.ints.set(127 - i, -1);
            src.longs.set(127 - i, -2L);
            send(src, dst, false);
            check(dst.values == original, "recover without replacing collection");
        }
        // A new receiver can apply a changed field without the previous packet.
        var fresh = new Holder();
        src.ints.set(75, 99);
        src.longs.set(75, 99L);
        src.values.set(75, 99);
        src.set.add(77);
        send(src, fresh, false);
    }

    public static void runAll() {
        checkReceiverResize();
        checkBidirectional(LogicalSide.SERVER, LogicalSide.CLIENT);
        checkBidirectional(LogicalSide.CLIENT, LogicalSide.SERVER);
        var source = new Holder();
        var target = new Holder();
        int[] shared = { 42 };
        for (int i = 0; i < 1024; i++) {
            source.values.add(i);
            source.ints.add(i);
            source.longs.add(i);
            source.set.add(i);
            source.mutable.add(shared);
        }
        check(send(source, target, false) > 1024, "initial full");
        var original = target.values;
        source.values.set(0, 1);
        source.values.set(1, -30); // Same list hash as [0, 1, ...].
        source.ints.set(1000, -7);
        source.longs.set(999, Long.MIN_VALUE);
        check(send(source, target, false) > 1024, "full list update");
        check(original == target.values, "receiver identity");
        source.values.set(900, null);
        check(send(source, target, false) > 1024, "null replacement");
        source.values.add(7);
        check(send(source, target, false) > 1024, "resize full");
        source.set.remove(5);
        source.set.add(-1);
        check(send(source, target, false) > 1024, "set full");
        shared[0]++;
        check(send(source, target, false) > 1024, "mutable full");
        for (int[] element : target.mutable) check(element[0] == 43, "aliased mutable element");

        var joining = new Holder();
        source.values.set(100, -1);
        send(source, joining, true);
        source.values.set(100, 100);
        check(send(source, joining, false) > 1024, "reverted observer edit");
        source.ints.set(77, 88);
        check(source.manager.updateFieldDirtyFlags(LogicalSide.SERVER, true), "pending edit");
        send(source, joining, true);
        send(source, target, false);
        source.values.set(26, 123);
        source.manager.markFieldsForSync("values");
        var subset = new FriendlyByteBuf(Unpooled.buffer());
        try {
            source.manager.writeFieldsToBuffer(LogicalSide.SERVER, subset, "values");
            joining.manager.readFieldsFromBuffer(LogicalSide.CLIENT, subset, "values");
            check(joining.values.equals(source.values), "targeted snapshot");
            check(send(source, target, false) > 1024, "manual refresh survives subset write");
        } finally {
            subset.release();
        }
    }
}
