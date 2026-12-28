package com.gto.datasynclib.test;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.FieldDataManager;
import com.gto.datasynclib.IFieldDataHolder;
import com.gto.datasynclib.annotations.SaveToDisk;
import com.gto.datasynclib.datastream.codec.CustomTypes;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.datastream.codec.JsonValueOps;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.util.JsonUtils;
import com.gto.datasynclib.util.NbtUtil;
import com.mojang.serialization.Codec;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Development-only test harness for {@link JsonValueOps} — the JSON carrier — driven directly rather
 * than through a game connection, the same way {@link DataSyncSelfTests} drives the managers.
 *
 * <p>It checks the three things that make a second carrier a carrier rather than a serializer:</p>
 * <ul>
 *   <li><strong>Every value type survives a document.</strong> Each creator's value goes through
 *       {@link JsonValueOps#toJson(Object)} / {@link JsonValueOps#fromJson(String)} and is read back
 *       through the typed getter, including the shapes JSON cannot name exactly (a parsed number, a
 *       {@code char}, a primitive array) and the ones it cannot name at all (the predicates overlap
 *       by design).</li>
 *   <li><strong>Payloads and converters come along.</strong> A {@code CustomTypes} tag payload
 *       travels as its tag tree and is handed back to the registered type (a binary payload is
 *       refused, since it has no human-readable form), and a value a
 *       {@link com.gto.datasynclib.datastream.codec.ValueConverters.Converter} covers
 *       travels as its payload — a {@code UUID} is the JSON long array the converter writes.</li>
 *   <li><strong>Real codecs run unchanged.</strong> A {@link FieldDataManager} saves a holder with
 *       {@link JsonValueOps}, the document is parsed again and read into a second holder, and the
 *       fields are compared. This is the same save path a game uses, with only the carrier
 *       swapped.</li>
 * </ul>
 *
 * <p>Run it in-game (a development client or server — {@link #runAll()} is called from the test block
 * entity's first tick) or standalone through {@link #main(String[])}.</p>
 */
public final class JsonValueOpsTests {

    private static final String LOG = "[JsonValueOpsTests] ";

    /**
     * The carrier under test — the whole implementation is this singleton.
     */
    private static final JsonValueOps OPS = JsonValueOps.INSTANCE;

    private final List<String> failures = new ArrayList<>();

    /**
     * Runs the JSON carrier suite.
     */
    public static void runAll() {
        new JsonValueOpsTests().run();
    }

    /**
     * Runs the suite in a plain JVM, bootstrapping the registries the codecs need first — see
     * {@link FieldSaveBenchmark#main(String[])} for the same arrangement.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        try {
            Bootstrap.bootStrap();
        } catch (Throwable t) {
            // outside Forge's launcher the vanilla bootstrap finishes and the network hook it ends
            // with fails; the registries the codecs need are up by then
        }
        DataSyncLib.init();
        runAll();
    }

    private void run() {
        var start = failures.size();
        scalars();
        containers();
        parsedNumbers();
        customPayloads();
        converters();
        binaryForm();
        framing();
        holderRoundTrip();
        unrepresentable();
        if (failures.size() == start) {
            log("all checks passed");
        } else {
            log((failures.size() - start) + " FAILURE(S): " + failures);
            throw new AssertionError(failures);
        }
    }

    // ---------------------------------------------------------------- values

    private void scalars() {
        expect("boolean", true, OPS.getBoolean(document(true)));
        expect("booleanFromByte", true, OPS.getBoolean(OPS.createByte((byte) 1)));
        expect("byte", (byte) -7, OPS.getByte(document((byte) -7)));
        expect("short", (short) 300, OPS.getShort(document((short) 300)));
        expect("char", 'x', OPS.getChar(document('x')));
        expect("int", 1234567, OPS.getInt(document(1234567)));
        expect("long", 1234567890123L, OPS.getLong(document(1234567890123L)));
        expect("float", 1.25f, OPS.getFloat(document(1.25f)));
        expect("double", 3.14159, OPS.getDouble(document(3.14159)));
        expect("string", "gtceu.machine.electric_furnace", OPS.getString(document("gtceu.machine.electric_furnace")));
        expect("unicode", "机器名称\uD83D\uDD25", OPS.getString(document("机器名称\uD83D\uDD25")));
        expect("null", true, OPS.isNull(document(OPS.createNull())));
        expect("jsonNullText", "null", OPS.toJson(OPS.createNull()));

        // the ids this carrier can name exactly, and the one it cannot recover from a document
        expect("typeId.boolean", ValueOps.Type.BOOLEAN, OPS.getTypeId(OPS.createBoolean(true)));
        expect("typeId.int", ValueOps.Type.INT, OPS.getTypeId(OPS.createInt(1)));
        expect("typeId.charAsString", ValueOps.Type.STRING, OPS.getTypeId(OPS.createChar('x')));
        expect("typeId.arrayAsList", ValueOps.Type.LIST, OPS.getTypeId(OPS.createIntArray(new int[]{1})));
        expect("typeId.parsedInt", ValueOps.Type.INT, OPS.getTypeId(OPS.fromJson("1")));
        expect("typeId.parsedLong", ValueOps.Type.LONG, OPS.getTypeId(OPS.fromJson("2147483648")));
        expect("typeId.parsedDouble", ValueOps.Type.DOUBLE, OPS.getTypeId(OPS.fromJson("1.5")));
        expect("typeId.string", ValueOps.Type.STRING, OPS.getTypeId(OPS.fromJson("\"a\"")));
        expect("typeId.null", ValueOps.Type.NULL, OPS.getTypeId(OPS.fromJson("null")));
    }

    private void containers() {
        expect("byteArray", "[1, 2, 3, 4]", Arrays.toString(OPS.getByteArray(document(new byte[]{1, 2, 3, 4}))));
        expect("intArray", "[1, 2, 3]", Arrays.toString(OPS.getIntArray(document(new int[]{1, 2, 3}))));
        expect("longArray", "[10, 20]", Arrays.toString(OPS.getLongArray(document(new long[]{10, 20}))));

        List<Object> elements = List.of(OPS.createInt(1), OPS.createString("two"), OPS.createBoolean(false));
        var list = OPS.getList(document(OPS.createList(elements)));
        expect("list.size", 3, list.size());
        expect("list[1]", "two", OPS.getString(list.get(1)));

        var map = new LinkedHashMap<String, Object>();
        map.put("a", OPS.createInt(1));
        map.put("b", OPS.createString("two"));
        var object = OPS.createList(List.of(OPS.createStringMap(map))).get(0);
        expect("nestedMap.a", 1, OPS.getInt(OPS.getStringMap(object).get("a")));
        expect("nestedMap.b", "two", OPS.getString(OPS.getStringMap(object).get("b")));

        var intMap = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>();
        intMap.put(7, OPS.createString("seven"));
        expect("intMap", "seven", OPS.getString(OPS.getIntMap(document(OPS.createIntMap(intMap))).get(7)));
        var longMap = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Object>();
        longMap.put(9L, OPS.createString("nine"));
        expect("longMap", "nine", OPS.getString(OPS.getLongMap(document(OPS.createLongMap(longMap))).get(9L)));

        expect("emptyList", "[]", OPS.toJson(OPS.createList(List.of())));
        expect("emptyMap", "{}", OPS.toJson(OPS.createStringMap(Map.of())));
        expect("isListOverlapsArrays", true, OPS.isList(OPS.createIntArray(new int[]{1})));
        expect("isIntArrayOverlapsList", true, OPS.isIntArray(OPS.createIntArray(new int[]{1})));
    }

    private void parsedNumbers() {
        var map = OPS.getStringMap(OPS.fromJson("{\"i\":1,\"l\":2147483648,\"d\":1.5,\"b\":1}"));
        expect("parsed.i", ValueOps.Type.INT, OPS.getTypeId(map.get("i")));
        expect("parsed.l", ValueOps.Type.LONG, OPS.getTypeId(map.get("l")));
        expect("parsed.d", ValueOps.Type.DOUBLE, OPS.getTypeId(map.get("d")));
        expect("parsed.b", true, OPS.getBoolean(map.get("b")));
        expect("parsed.byteRange", 127, OPS.getInt(OPS.fromJson("127")));
        expect("byteOutOfRange", true, throwsRuntime(() -> OPS.getByte(OPS.createInt(300))));
        expect("fractionAsInt", true, throwsRuntime(() -> OPS.getInt(OPS.fromJson("1.5"))));
    }

    private void customPayloads() {
        // a tag payload: the document carries the value its codec writes, not base64
        var json = OPS.fromJson("{\"x\":[1,2,3]}");
        var carrier = OPS.createCustom(JsonUtils.JSON_TYPE, json);
        expect("custom.typeId", ValueOps.Type.CUSTOM, OPS.getTypeId(carrier));
        expect("custom.id", JsonUtils.JSON_TYPE.id(), OPS.getCustomId(carrier));
        expect("custom.roundTrip", json, OPS.getCustom(JsonUtils.JSON_TYPE, document(carrier)));
        expect("custom.arrayShape", true, OPS.toJson(carrier).startsWith("[\"$custom\","));
        expect("custom.inlineJson", true, OPS.toJson(carrier).contains("{\"x\":[1,2,3]}"));
        expect("custom.notAList", true, throwsRuntime(() -> OPS.getList(carrier)));

        // the NBT payload is a tag too: a JSON document shows the compound itself
        var tag = new CompoundTag();
        tag.putInt("a", 1);
        tag.putString("b", "two");
        var nbt = OPS.createCustom(NbtUtil.TAG_TYPE, tag);
        var nbtJson = OPS.toJson(nbt);
        expect("custom.nbtInline", true, nbtJson.contains("\"a\":1") && nbtJson.contains("\"b\":\"two\""));
        var nbtBack = (CompoundTag) OPS.getCustom(NbtUtil.TAG_TYPE, document(nbt));
        // JSON has one number type, so the tag keeps the value, not the width it was written with
        expect("custom.nbt.int", 1, nbtBack.getInt("a"));
        expect("custom.nbt.string", "two", nbtBack.getString("b"));
        expect("custom.wrongType", true, throwsRuntime(() -> OPS.getCustom(JsonUtils.JSON_TYPE, nbt)));
        expect("custom.notAMap", true, throwsRuntime(() -> OPS.getStringMap(nbt)));
        // only the marked three-element shape is custom: an ordinary mixed pair stays a list
        expect("custom.pairIsList.typeId", ValueOps.Type.LIST, OPS.getTypeId(OPS.fromJson("[1,\"x\"]")));
        expect("custom.pairIsList.size", 2, OPS.getList(OPS.fromJson("[1,\"x\"]")).size());

        // a tag type with no byte format of its own: the codec is the payload, and the binary carrier
        // stores it through the JavaOps bridge
        var point = new Point(3, -7);
        var pointCarrier = OPS.createCustom(pointType(), point);
        expect("custom.tag.point", point, OPS.getCustom(pointType(), document(pointCarrier)));
        expect("custom.tag.pointInline", true, OPS.toJson(pointCarrier).contains("[3,-7]"));
        var binary = JavaValueOps.INSTANCE.toBytes(JavaValueOps.INSTANCE.createCustom(pointType(), point));
        expect("custom.tag.byteForm", point,
                JavaValueOps.INSTANCE.getCustom(pointType(), JavaValueOps.INSTANCE.fromBytes(binary)));

        // a binary-mode payload has no human-readable form: a JSON document refuses it and says so
        // (the binary carrier stores it, a tag type would make it visible)
        expect("custom.binary.rejectedWrite", true,
                throwsRuntime(() -> OPS.createCustom(binaryType(), "payload")));
        expect("custom.binary.rejectedRead", true, throwsRuntime(() -> OPS.getCustom(binaryType(),
                OPS.fromJson("[\"$custom\"," + binaryType().id() + ",\"payload\"]"))));
        expect("custom.binary.javaStoresIt", "payload",
                JavaValueOps.INSTANCE.getCustom(binaryType(), JavaValueOps.INSTANCE.fromBytes(
                        JavaValueOps.INSTANCE.toBytes(JavaValueOps.INSTANCE.createCustom(binaryType(), "payload")))));

        // a value the Java carrier built (its Custom record) is understood as the same payload, so a
        // save written with the native carrier can be dumped as JSON without re-encoding it
        var javaCustom = JavaValueOps.INSTANCE.createCustom(NbtUtil.TAG_TYPE, tag);
        var javaBack = (CompoundTag) OPS.getCustom(NbtUtil.TAG_TYPE, document(javaCustom));
        expect("custom.javaCarrier.int", 1, javaBack.getInt("a"));
        expect("custom.javaCarrierSave", true,
                OPS.toJson(new Holder().getFieldDataManager().writeToValue(JavaValueOps.INSTANCE))
                        .contains("\"energy\":1234567"));
    }

    /**
     * A tag payload defined by a codec alone — no write/read pair — so the binary carrier's derived
     * byte form (the codec through {@link com.gto.datasynclib.datastream.codec.JavaOps}) is exercised.
     */
    private static CustomTypes.Type<Point> POINT_TYPE;

    private static CustomTypes.Type<String> BINARY_TYPE;

    private static CustomTypes.Type<Point> pointType() {
        if (POINT_TYPE == null) {
            POINT_TYPE = CustomTypes.Type.tag("datasynclib:test_point", Codec.INT.listOf().xmap(
                    list -> new Point(list.get(0), list.get(1)),
                    point -> List.of(point.x(), point.y()))).build();
        }
        return POINT_TYPE;
    }

    /**
     * A binary payload with a hand-written byte form, so the base64 branch of the JSON carrier is
     * exercised.
     */
    private static CustomTypes.Type<String> binaryType() {
        if (BINARY_TYPE == null) {
            BINARY_TYPE = CustomTypes.Type.<String>binary("datasynclib:test_binary")
                    .write((value, buffer) -> JavaValueOps.writeString(buffer, value))
                    .read(JavaValueOps::readString)
                    .build();
        }
        return BINARY_TYPE;
    }

    /**
     * The payload of the tag-mode test above — an ordinary record, carried by a list codec.
     */
    record Point(int x, int y) {
    }

    private void converters() {
        var uuid = UUID.fromString("12345678-1234-5678-1234-567812345678");
        // no SELF: the registered converter writes the long pair, and reading asks the same converter
        var json = OPS.toJson(uuid);
        expect("converter.payload", "[1311768465173141112,1311768465173141112]", json);
        expect("converter.back", uuid, OPS.getSelf(OPS.fromJson(json), UUID.class));
    }

    /**
     * {@code toBytes}/{@code fromBytes} are the compact binary form, not JSON text: a kind byte, then
     * the body. A scalar and a container round-trip, the result is not text, and a truncated payload
     * fails instead of being read past.
     */
    private void binaryForm() {
        var scalar = OPS.toBytes(OPS.createInt(1234567));
        expect("bytes.scalar.roundTrip", 1234567, OPS.getInt(OPS.fromBytes(scalar)));
        expect("bytes.scalar.notText", true, scalar.length > 0 && scalar[0] != '{' && scalar[0] != '[');

        var map = new LinkedHashMap<String, Object>();
        map.put("a", OPS.createInt(1));
        map.put("b", OPS.createString("two"));
        var container = OPS.toBytes(OPS.createStringMap(map));
        var containerBack = OPS.getStringMap(OPS.fromBytes(container));
        expect("bytes.container.a", 1, OPS.getInt(containerBack.get("a")));
        expect("bytes.container.b", "two", OPS.getString(containerBack.get("b")));
        expect("bytes.container.kind", true, container.length > 0 && container[0] == 3);

        expect("bytes.truncated", true, throwsRuntime(() -> OPS.fromBytes(new byte[]{1, 4, 0})));
        expect("bytes.empty", true, throwsRuntime(() -> OPS.fromBytes(new byte[0])));
    }

    private void framing() {
        var buffer = Unpooled.buffer();
        try {
            OPS.writeValue(OPS.createInt(1), buffer);
            OPS.writeValue(OPS.createString("two"), buffer);
            expect("framed.int", 1, OPS.getInt(OPS.readValue(buffer)));
            expect("framed.string", "two", OPS.getString(OPS.readValue(buffer)));
            expect("framed.consumed", 0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    // ---------------------------------------------------------------- the save path

    private void holderRoundTrip() {
        var holder = new Holder();
        var manager = holder.getFieldDataManager();
        var json = OPS.toJson(manager.writeToValue(OPS));
        var target = new Holder();
        target.getFieldDataManager().readFromValue(OPS.fromJson(json), OPS);

        log("holder document: " + json);
        expect("holder.json.energy", true, json.contains("\"energy\":1234567"));
        expect("holder.json.name", true, json.contains("\"machineId\":\"gtceu.machine.electric_furnace\""));
        expect("holder.json.inputs", true, json.contains("\"inputs\":[1,2,3,4,5]"));
        expect("holder.json.char", true, json.contains("\"mark\":\"x\""));
        // a Java map field keeps the codec's list-of-pairs shape; it is the codec's form, not JSON's
        expect("holder.json.mapField", true, json.contains("\"counters\":["));

        expect("holder.energy", holder.energy, target.energy);
        expect("holder.total", holder.total, target.total);
        expect("holder.active", holder.active, target.active);
        expect("holder.ratio", holder.ratio, target.ratio);
        expect("holder.output", holder.output, target.output);
        expect("holder.machineId", holder.machineId, target.machineId);
        expect("holder.mark", holder.mark, target.mark);
        expect("holder.inputs", holder.inputs, target.inputs);
        expect("holder.timers", holder.timers, target.timers);
        expect("holder.payload", holder.payload, target.payload);
        expect("holder.counters", holder.counters, target.counters);
    }

    private void unrepresentable() {
        expect("self.rejected", true, throwsRuntime(() -> OPS.toJson(new Object())));
        expect("self.typeId", ValueOps.Type.SELF, OPS.getTypeId(new Object()));
        expect("json.broken", true, throwsRuntime(() -> OPS.fromJson("{oops")));
        // a plain Java value is accepted on the way out: it becomes the JSON it is
        expect("plain.int", 5, OPS.getInt(document(5)));
    }

    // ---------------------------------------------------------------- harness

    /**
     * The value's document, then the value parsed back — the pair every round-trip check uses.
     */
    private static Object document(Object value) {
        return OPS.fromJson(OPS.toJson(value));
    }

    private void expect(String name, Object expected, Object actual) {
        if (!Objects.deepEquals(expected, actual)) {
            failures.add(name + " (expected " + expected + ", was " + actual + ")");
            log("FAIL " + name + ": expected " + expected + ", was " + actual);
        }
    }

    private static boolean throwsRuntime(Runnable runnable) {
        try {
            runnable.run();
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static void log(String message) {
        DataSyncLib.LOGGER.info("{}{}", LOG, message);
    }

    /**
     * The holder the round trip runs on: the usual machine mix plus the two shapes JSON is weakest at
     * — a {@code char} and a Java map field.
     */
    public static final class Holder implements IFieldDataHolder {

        @SaveToDisk
        int energy = 1234567;

        @SaveToDisk
        long total = 1234567890123L;

        @SaveToDisk
        boolean active = true;

        @SaveToDisk
        float ratio = 1.25f;

        @SaveToDisk
        double output = 3.14159;

        @SaveToDisk
        String machineId = "gtceu.machine.electric_furnace";

        @SaveToDisk
        char mark = 'x';

        @SaveToDisk
        int[] inputs = {1, 2, 3, 4, 5};

        @SaveToDisk
        long[] timers = {10L, 20L};

        @SaveToDisk
        byte[] payload = {1, 2};

        @SaveToDisk
        Map<String, Integer> counters = new HashMap<>(Map.of("crafted", 12, "failed", 3));

        private final FieldDataManager manager = new FieldDataManager(this);

        @Override
        public FieldDataManager getFieldDataManager() {
            return manager;
        }

        @Override
        public void writeCustomSaveData(Map<String, Object> data, ValueOps ops) {
            ops.putInt(data, "custom", 777);
        }
    }
}
