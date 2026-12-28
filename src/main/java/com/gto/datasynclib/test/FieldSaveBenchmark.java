package com.gto.datasynclib.test;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.annotations.SaveToDisk;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.datastream.codec.JsonValueOps;
import com.gto.datasynclib.datastream.codec.ValueOps;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Development-only benchmark for the <strong>disk-save path</strong>: the pair
 * {@link FieldDataManager#writeToValue(ValueOps)} + {@link ValueOps#toBytes(Object)} that
 * {@link com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity#saveAdditional} runs for every
 * block entity on every chunk save.
 *
 * <p>The holder below is a deliberately ordinary one — primitives, strings, primitive arrays, a
 * string-keyed map and a little custom save data, the shape a machine block entity has — because the
 * two costs this benchmark exists to watch are proportional to the number of entries: building the
 * carrier map (one boxed value and one hash-map entry per saved field) and writing it to bytes (a key
 * and a value per entry, then a copy out of the buffer).</p>
 *
 * <h3>What it measures</h3>
 * <ul>
 *   <li><strong>{@code writeToValue}</strong> — reading every {@code @SaveToDisk} field through its
 *       codec and collecting it into the carrier map.</li>
 *   <li><strong>{@code toBytes}</strong> — encoding that map with {@link JavaValueOps}: the type id,
 *       the entry count, every key and value, then copying the bytes out of the buffer.</li>
 *   <li><strong>{@code save}</strong> — the two together, which is one {@code saveAdditional} of a
 *       holder.</li>
 *   <li><strong>{@code json.toBytes} / {@code json.toJson}</strong> — the same holder through the JSON
 *       carrier, compact binary against text: the two forms of the same tree, so the cost of the
 *       human-readable one stays visible.</li>
 *   <li><strong>{@code defaultToBytes}</strong> — the generic {@link ValueOps#toBytes(Object)}
 *       implementation as it was (a pooled <em>direct</em> buffer of 256 bytes, grown as needed),
 *       kept as the reference the heap-buffer fast path was measured against. It writes the same
 *       bytes through the same {@link ValueOps#writeValue(Object, io.netty.buffer.ByteBuf)}, so the
 *       difference is the buffer, not the format.</li>
 * </ul>
 *
 * <h3>How to run</h3>
 * <p>{@link #main(String[])} runs it in a plain JVM — an IDE run configuration or a command line with
 * the development classpath. It bootstraps Minecraft's registries first (registering the library's
 * codecs touches them) and then {@link DataSyncLib#init()}; both are no-ops inside a running game.
 * {@link #runAll()} is the in-game form, for calling from a development client or server the way
 * {@link DataSyncSelfTests} is called — it measures the server thread, so run it on a quiet world,
 * and it uses the defaults above instead of arguments.</p>
 *
 * <p><strong>Reading the numbers:</strong> every scenario is warmed up, then run for several
 * one-second rounds; the report shows the minimum and the median nanoseconds per operation. The
 * minimum is the least noisy estimate on a shared machine, so compare rounds of the same run rather
 * than absolute values across machines. One operation is one save of the holder: a block entity save
 * is a few microseconds, so across the thousands of holders a chunk save writes, a difference of a
 * microsecond per holder is milliseconds on the server thread.</p>
 */
public final class FieldSaveBenchmark {

    private static final String LOG = "[FieldSaveBenchmark] ";

    /**
     * Rounds per scenario and seconds per round for {@link #runAll()}; {@link #main(String[])} takes
     * them from the command line instead.
     */
    private static final int DEFAULT_ROUNDS = 3;

    private static final long DEFAULT_SECONDS = 1;

    private FieldSaveBenchmark() {
    }

    /**
     * Runs the benchmark in a plain JVM, with command-line overrides:
     * {@code [rounds] [secondsPerRound]}.
     *
     * @param args optional round count and seconds per round
     */
    public static void main(String[] args) {
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_ROUNDS;
        long seconds = args.length > 1 ? Long.parseLong(args[1]) : DEFAULT_SECONDS;
        prepare();
        run(rounds, seconds);
    }

    /**
     * Runs the benchmark in the current game process — see the class documentation.
     */
    public static void runAll() {
        run(DEFAULT_ROUNDS, DEFAULT_SECONDS);
    }

    /**
     * Brings up what the benchmark needs outside a running game: Minecraft's registries (the codec
     * table touches them) and the library's own tables ({@link DataSyncLib#init()}).
     *
     * <p>Inside a development client or server both are already up — {@code bootStrap()} is a no-op
     * and {@code init()} returns immediately — so the same code runs in both places.</p>
     */
    private static void prepare() {
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable t) {
            // Outside Forge's launcher the vanilla bootstrap finishes and the network hook it ends
            // with fails (there is no FML channel registry); the registries the codecs need are up
            // by then, which is all this benchmark uses.
        }
        DataSyncLib.init();
    }

    /**
     * The benchmark body: correctness first, then one measurement run per scenario.
     */
    private static void run(int rounds, long seconds) {
        var holder = new Holder();
        var manager = holder.getFieldDataManager();
        var ops = JavaValueOps.INSTANCE;

        var value = manager.writeToValue(ops);
        var bytes = ops.toBytes(value);
        log("payload " + bytes.length + " bytes, " + ((Map<?, ?>) value).size() + " entries");
        checkRoundTrip(ops);

        var writeToValue = measure(rounds, seconds, () -> manager.writeToValue(ops));
        var toBytes = measure(rounds, seconds, () -> ops.toBytes(value));
        var save = measure(rounds, seconds, () -> ops.toBytes(manager.writeToValue(ops)));
        var direct = measure(rounds, seconds, () -> manager.writeSaveBytes(ops));
        var reference = measure(rounds, seconds, () -> defaultToBytes(ops, value));

        log("");
        log("one save of the holder:");
        log(fixed("writeToValue", writeToValue));
        log(fixed("toBytes", toBytes));
        log(fixed("save", save));
        log(fixed("writeSaveBytes", direct));
        log("");
        log(fixed("defaultToBytes", reference));
        log(String.format(Locale.ROOT, "toBytes is %.2fx faster than the pooled-direct reference (minimum)",
                reference[0] / toBytes[0]));

        // The same holder through the JSON carrier: its compact form is what a byte boundary uses, its
        // text form is for people — measuring both keeps that difference visible.
        var json = JsonValueOps.INSTANCE;
        var jsonValue = manager.writeToValue(json);
        var jsonBytes = json.toBytes(jsonValue);
        log("");
        log("the same holder through the JSON carrier (" + jsonBytes.length + " binary bytes, "
                + json.toJson(jsonValue).length() + " text chars):");
        log(fixed("json.toBytes", measure(rounds, seconds, () -> json.toBytes(jsonValue))));
        log(fixed("json.toJson", measure(rounds, seconds, () -> json.toJson(jsonValue))));
        log(fixed("json.fromBytes", measure(rounds, seconds, () -> json.fromBytes(jsonBytes))));
    }

    // ---------------------------------------------------------------- measurement

    /**
     * One scenario: warmed up, then run for {@code rounds} rounds of {@code seconds} each.
     *
     * @return {@code {min, median, mean}} in nanoseconds per operation
     */
    private static double[] measure(int rounds, long seconds, Runnable op) {
        // a fixed batch keeps the timed body to the operation itself; batches are counted, so a round
        // cut short by its deadline is still measured per operation
        final int batch = 4096;
        long warmEnd = System.nanoTime() + 1_000_000_000L;
        while (System.nanoTime() < warmEnd) {
            for (int i = 0; i < batch; i++) op.run();
        }

        var perOp = new double[Math.max(1, rounds)];
        for (int round = 0; round < perOp.length; round++) {
            long end = System.nanoTime() + seconds * 1_000_000_000L;
            long done = 0;
            long start = System.nanoTime();
            while (System.nanoTime() < end) {
                for (int i = 0; i < batch; i++) op.run();
                done += batch;
            }
            perOp[round] = (System.nanoTime() - start) / (double) done;
        }
        var sorted = perOp.clone();
        Arrays.sort(sorted);
        return new double[]{
                sorted[0],
                sorted[sorted.length / 2],
                Arrays.stream(perOp).average().orElseThrow()
        };
    }

    private static String fixed(String name, double[] measured) {
        return String.format(Locale.ROOT, "%-15s min %8.1f  median %8.1f  mean %8.1f ns/op",
                name, measured[0], measured[1], measured[2]);
    }

    /**
     * The generic {@link ValueOps#toBytes(Object)} body as it was before the heap-buffer change: a
     * pooled direct buffer, its bytes copied into the result. Same {@code writeValue}, same bytes.
     */
    private static byte[] defaultToBytes(ValueOps ops, Object value) {
        var buf = io.netty.buffer.ByteBufAllocator.DEFAULT.buffer();
        try {
            ops.writeValue(value, buf);
            var result = new byte[buf.readableBytes()];
            buf.getBytes(buf.readerIndex(), result);
            return result;
        } finally {
            buf.release();
        }
    }

    /**
     * Encodes a fresh holder, reads it back into another one and compares the restored values. A
     * benchmark that measures a broken save path is worse than no benchmark, and this is also how a
     * change to the encoding is caught.
     */
    private static void checkRoundTrip(ValueOps ops) {
        var source = new Holder();
        var target = new Holder();
        var payload = ops.toBytes(source.getFieldDataManager().writeToValue(ops));
        target.getFieldDataManager().readFromValue(ops.fromBytes(payload), ops);

        if (source.energy != target.energy
                || source.totalTicks != target.totalTicks
                || source.active != target.active
                || source.efficiency != target.efficiency
                || !source.machineId.equals(target.machineId)
                || !Arrays.equals(source.inputs, target.inputs)
                || !Objects.equals(source.counters, target.counters)
                || source.displayName.length() != target.displayName.length()) {
            log("ROUND TRIP FAILED");
            throw new IllegalStateException("round trip failed");
        }
        log("round trip ok");
    }

    // ---------------------------------------------------------------- the holder

    /**
     * A block-entity-shaped holder: a mix of primitives, strings, primitive arrays, a string-keyed
     * map and two custom save entries, which is what makes the entry count (and with it the map and
     * the payload size) representative. Every value differs from a default, so no field is skipped
     * and the benchmark measures the full write.
     */
    public static final class Holder implements IFieldDataHolder {

        @SaveToDisk
        int energy = 1234567;

        @SaveToDisk
        int progress = 7654321;

        @SaveToDisk
        long totalTicks = 1234567890123L;

        @SaveToDisk
        long lastTick = -987654321L;

        @SaveToDisk
        boolean active = true;

        @SaveToDisk
        boolean muffled = false;

        @SaveToDisk
        float efficiency = 1.25f;

        @SaveToDisk
        double output = 3.14159;

        @SaveToDisk
        String machineId = "gtceu.machine.electric_furnace";

        @SaveToDisk
        String tier = "LV";

        @SaveToDisk
        int[] inputs = {1, 2, 3, 4, 5};

        @SaveToDisk
        long[] timers = {10L, 20L, 30L};

        @SaveToDisk
        byte[] payload = {1, 2, 3, 4};

        @SaveToDisk
        int capacity = Integer.MAX_VALUE;

        @SaveToDisk
        int parallel = 42;

        @SaveToDisk
        long voltage = 0L;

        @SaveToDisk
        String label = "a";

        @SaveToDisk
        String displayName = "Some longer display name for a machine";

        @SaveToDisk
        String address = "192.168.0.1";

        @SaveToDisk
        int mode = 1;

        @SaveToDisk
        Map<String, Integer> counters = new HashMap<>(Map.of("crafted", 12, "failed", 3));

        private final FieldDataManager manager = new FieldDataManager(this);

        @Override
        public FieldDataManager getFieldDataManager() {
            return manager;
        }

        @Override
        public void writeCustomSaveData(Map<String, Object> data, ValueOps ops) {
            ops.putInt(data, "custom_progress", 777);
            ops.putString(data, "custom_status", "RUNNING");
        }
    }

    private static void log(String message) {
        DataSyncLib.LOGGER.info("{}{}", LOG, message);
    }
}
