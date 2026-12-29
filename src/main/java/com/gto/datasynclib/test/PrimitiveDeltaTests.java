package com.gto.datasynclib.test;

import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.annotations.Access;
import com.gto.datasynclib.annotations.SyncToClient;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

import java.util.Arrays;

import static com.gto.datasynclib.LogicalSide.CLIENT;
import static com.gto.datasynclib.LogicalSide.SERVER;

public final class PrimitiveDeltaTests {
    private static final int SIZE = 130;

    static final class Holder implements IFieldDataHolder {
        @SyncToClient @Access boolean[] flags = new boolean[SIZE];
        @SyncToClient @Access byte[] bytes = new byte[SIZE];
        @SyncToClient @Access short[] shorts = new short[SIZE];
        @SyncToClient @Access char[] chars = new char[SIZE];
        @SyncToClient @Access int[] ints = new int[SIZE];
        @SyncToClient @Access long[] longs = new long[SIZE];
        @SyncToClient @Access float[] floats = new float[SIZE];
        @SyncToClient @Access double[] doubles = new double[SIZE];
        private final FieldDataManager manager = new FieldDataManager(this);

        @Override
        public FieldDataManager getFieldDataManager() {
            return manager;
        }

        Object[] values() {
            return new Object[]{flags, bytes, shorts, chars, ints, longs, floats, doubles};
        }
    }

    public static void runAll() {
        var src = new Holder();
        var dst = new Holder();
        var observer = new Holder();
        var manager = src.manager;
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            check(manager.updateFieldDirtyFlags(SERVER, true), "initial detection");
            manager.writeToNetworkBuffer(SERVER, buf, false);
            int full = buf.readableBytes();
            check(full >= SIZE * 8, "initial full payload");
            dst.manager.readFromNetworkBuffer(CLIENT, buf);
            check(!manager.updateFieldDirtyFlags(SERVER, true), "stable after full");

            src.flags[0] = true;
            src.bytes[1] = -1;
            src.shorts[2] = Short.MIN_VALUE;
            src.chars[3] = Character.MAX_VALUE;
            src.ints[4] = Integer.MIN_VALUE;
            src.longs[5] = Long.MIN_VALUE;
            src.floats[6] = Float.NaN;
            src.doubles[SIZE - 1] = -0.0;
            check(manager.updateFieldDirtyFlags(SERVER, true), "sparse detection");
            manager.clearAllChangeMarks();
            manager.clearChanged();
            check(manager.updateFieldDirtyFlags(SERVER, true), "recover cleared marks");
            manager.writeNetworkSnapshot(SERVER, buf);
            observer.manager.readFromNetworkBuffer(CLIENT, buf);
            check(Arrays.deepEquals(src.values(), observer.values()), "observer snapshot");
            src.ints[4] = 0;
            src.ints[128] = -9;
            manager.writeToNetworkBuffer(SERVER, buf, false);
            check(buf.readableBytes() < full / 4, "sparse payload");
            buf.markReaderIndex();
            dst.manager.readFromNetworkBuffer(CLIENT, buf);
            buf.resetReaderIndex();
            observer.manager.readFromNetworkBuffer(CLIENT, buf);
            check(Arrays.deepEquals(src.values(), dst.values()), "pending broadcast");
            check(Arrays.deepEquals(src.values(), observer.values()), "observer reversion");
            check(!manager.updateFieldDirtyFlags(SERVER, true), "stable after delta");

            src.ints = src.ints.clone();
            check(manager.updateFieldDirtyFlags(SERVER, true), "reference replacement");
            expectFull(src, dst, buf, SIZE);
            src.ints[0] = 7;
            check(manager.updateFieldDirtyFlags(SERVER, true), "in-place edit");
            manager.markFieldsForSync("ints");
            expectFull(src, dst, buf, SIZE);
            Arrays.fill(src.ints, 8);
            check(manager.updateFieldDirtyFlags(SERVER, true), "dense detection");
            expectFull(src, dst, buf, SIZE);
            reject(dst, buf, SIZE - 1, 0);
            reject(dst, buf, SIZE, -1);
            reject(dst, buf, SIZE, SIZE + 1);
            reject(dst, buf, SIZE, 1, -1);
            reject(dst, buf, SIZE, 1, SIZE);
            reject(dst, buf, SIZE, 2, 1, 7, 1);
            reject(dst, buf, SIZE, 2, 1, 7, 0);
            src.ints = new int[0];
            dst.ints = new int[0];
            check(manager.updateFieldDirtyFlags(SERVER, true), "empty replacement");
            expectFull(src, dst, buf, 0);
        } finally {
            buf.release();
        }
    }

    private static void expectFull(Holder src, Holder dst, FriendlyByteBuf buf, int length) {
        buf.clear();
        src.manager.writeToNetworkBuffer(SERVER, buf, false);
        buf.markReaderIndex();
        buf.readVarInt();
        check(buf.readVarInt() == length && buf.readVarInt() == 0, "expected full frame");
        buf.resetReaderIndex();
        dst.manager.readFromNetworkBuffer(CLIENT, buf);
        check(Arrays.equals(src.ints, dst.ints), "full round trip");
    }

    private static void reject(Holder dst, FriendlyByteBuf buf, int... frame) {
        buf.clear();
        for (int value : frame) buf.writeVarInt(value);
        try {
            dst.manager.readFieldsFromBuffer(CLIENT, buf, "ints");
            throw new AssertionError("Accepted invalid frame " + Arrays.toString(frame));
        } catch (IllegalArgumentException expected) {
            // Invalid headers and indices must fail before reading the offending value.
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Primitive delta: " + label);
    }
}
