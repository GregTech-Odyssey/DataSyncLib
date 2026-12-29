package com.gto.datasynclib.test;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.datastream.codec.CustomTypes;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.datastream.codec.NbtValueOps;
import com.gto.datasynclib.datastream.codec.ValueOps;
import com.gto.datasynclib.util.JsonUtils;
import com.gto.datasynclib.util.NbtUtil;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Development-only test harness for {@link NbtValueOps} — the NBT carrier — driven directly rather
 * than through a game connection, the same way {@link JsonValueOpsTests} drives the JSON carrier.
 *
 * <p>It checks the parts that are specific to NBT:</p>
 * <ul>
 *   <li><strong>Lists are index-keyed compounds.</strong> A mixed list is the {@code {"0": …,
 *       "1": …}} shape, not a {@code ListTag}; a {@code ListTag} is still read, and both getters agree
 *       on a compound of numeric keys (the documented overlap with an int map).</li>
 *   <li><strong>Absence and payloads are the reserved compounds.</strong> {@code {"$null": 1b}} for
 *       an absent value, {@code {"$custom": id, "$payload": tag}} for a payload — a tag payload
 *       inline, a binary payload as its byte array, and a JSON payload converted from
 *       {@code JsonOps}.</li>
 *   <li><strong>The byte form is ordinary NBT.</strong> {@code toBytes} starts with the tag's own
 *       type byte, so the payload is an NBT tag stream; a scalar, a container and a payload all
 *       round-trip through it, and the framing writes one tag after another.</li>
 *   <li><strong>Real codecs run unchanged.</strong> The same {@link JsonValueOpsTests.Holder} is
 *       saved through a {@code FieldDataManager} on this carrier and read into a second holder.</li>
 * </ul>
 *
 * <p>Run it in-game (a development client or server — {@link #runAll()} is called from the test block
 * entity's first tick) or standalone through {@link #main(String[])}.</p>
 */
public final class NbtValueOpsTests {

    private static final String LOG = "[NbtValueOpsTests] ";

    /**
     * The carrier under test — the whole implementation is this singleton.
     */
    private static final NbtValueOps OPS = NbtValueOps.INSTANCE;

    private final List<String> failures = new ArrayList<>();

    /**
     * Runs the NBT carrier suite.
     */
    public static void runAll() {
        new NbtValueOpsTests().run();
    }

    /**
     * Runs the suite in a plain JVM, bootstrapping the registries the codecs need first.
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
        lists();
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
        expect("string", "gtceu.machine.electric_furnace",
                OPS.getString(document("gtceu.machine.electric_furnace")));
        expect("null", true, OPS.isNull(document(OPS.createNull())));

        // the ids this carrier can name exactly, and the ones NBT cannot recover a shape from
        expect("typeId.byte", ValueOps.Type.BYTE, OPS.getTypeId(OPS.createByte((byte) 1)));
        expect("typeId.booleanIsByte", ValueOps.Type.BYTE, OPS.getTypeId(OPS.createBoolean(true)));
        expect("typeId.int", ValueOps.Type.INT, OPS.getTypeId(OPS.createInt(1)));
        expect("typeId.charAsString", ValueOps.Type.STRING, OPS.getTypeId(OPS.createChar('x')));
        expect("typeId.byteArray", ValueOps.Type.BYTE_ARRAY, OPS.getTypeId(OPS.createByteArray(new byte[]{1})));
        expect("typeId.listAsCompound", ValueOps.Type.LIST, OPS.getTypeId(OPS.createList(List.of(OPS.createInt(1)))));
        expect("typeId.null", ValueOps.Type.NULL, OPS.getTypeId(OPS.createNull()));

        expect("intFromByte", 1, OPS.getInt(OPS.createByte((byte) 1)));
        expect("byteOutOfRange", true, throwsRuntime(() -> OPS.getByte(OPS.createInt(300))));
        expect("fractionAsInt", true, throwsRuntime(() -> OPS.getInt(OPS.createDouble(1.5))));
    }

    private void containers() {
        expect("byteArray", "[1, 2, 3, 4]", Arrays.toString(OPS.getByteArray(document(new byte[]{1, 2, 3, 4}))));
        expect("intArray", "[1, 2, 3]", Arrays.toString(OPS.getIntArray(document(new int[]{1, 2, 3}))));
        expect("longArray", "[10, 20]", Arrays.toString(OPS.getLongArray(document(new long[]{10, 20}))));

        var map = new LinkedHashMap<String, Object>();
        map.put("a", OPS.createInt(1));
        map.put("b", OPS.createString("two"));
        var object = OPS.getList(OPS.createList(List.of(OPS.createStringMap(map)))).get(0);
        expect("nestedMap.a", 1, OPS.getInt(OPS.getStringMap(object).get("a")));
        expect("nestedMap.b", "two", OPS.getString(OPS.getStringMap(object).get("b")));

        var intMap = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<Object>();
        intMap.put(7, OPS.createString("seven"));
        expect("intMap", "seven", OPS.getString(OPS.getIntMap(document(OPS.createIntMap(intMap))).get(7)));
        var longMap = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Object>();
        longMap.put(9L, OPS.createString("nine"));
        expect("longMap", "nine", OPS.getString(OPS.getLongMap(document(OPS.createLongMap(longMap))).get(9L)));
    }

    /**
     * The NBT-specific shape: a list is a compound keyed {@code "0"}…{@code "n-1"}, a {@code ListTag}
     * is read too, and a compound of numeric keys is both a list and a map (the documented overlap).
     */
    private void lists() {
        var mixed = OPS.createList(List.of(
                OPS.createInt(1),
                OPS.createString("two"),
                OPS.createList(List.of(OPS.createBoolean(false)))));
        expect("list.isCompound", true, mixed instanceof CompoundTag);
        expect("list.shape", true, ((CompoundTag) mixed).contains("0") && ((CompoundTag) mixed).contains("1")
                && ((CompoundTag) mixed).contains("2"));
        expect("list.first", 1, OPS.getInt(((CompoundTag) mixed).get("0")));

        var back = OPS.getList(document(mixed));
        expect("list.size", 3, back.size());
        expect("list[1]", "two", OPS.getString(back.get(1)));
        expect("list.nested", false, OPS.getBoolean(OPS.getList(back.get(2)).get(0)));

        // a ListTag is still accepted on the way in, and reads in its own order
        var tag = new ListTag();
        tag.add(OPS.createInt(3));
        tag.add(OPS.createInt(4));
        var fromTag = OPS.getList(tag);
        expect("listTag.size", 2, fromTag.size());
        expect("listTag[0]", 3, OPS.getInt(fromTag.get(0)));

        // the overlap: a compound of numeric keys is the list shape and an int map at once
        var indexed = OPS.createIntMap(new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(
                Map.of(0, OPS.createString("a"), 1, OPS.createString("b"))));
        expect("list.overlapsIntMap", true, OPS.isList(indexed) && OPS.isIntMap(indexed));

        // an empty list is an empty compound; an empty map is the same value, read either way
        expect("emptyList.size", 0, OPS.getList(OPS.createList(List.of())).size());
        expect("emptyMap.size", 0, OPS.getStringMap(OPS.createStringMap(Map.of())).size());
    }

    private void customPayloads() {
        // an NBT payload: the tag itself, inline
        var tag = new CompoundTag();
        tag.putInt("a", 1);
        tag.putString("b", "two");
        var nbt = OPS.createCustom(NbtUtil.TAG_TYPE, tag);
        expect("custom.typeId", ValueOps.Type.CUSTOM, OPS.getTypeId(nbt));
        expect("custom.id", NbtUtil.TAG_TYPE.id(), OPS.getCustomId(nbt));
        var nbtBack = (CompoundTag) OPS.getCustom(NbtUtil.TAG_TYPE, document(nbt));
        expect("custom.nbt.int", 1, nbtBack.getInt("a"));
        expect("custom.nbt.string", "two", nbtBack.getString("b"));
        expect("custom.nbt.inline", true, ((CompoundTag) nbt).get("$payload") instanceof CompoundTag);

        // a JSON payload converts to NBT on the way in and back on the way out
        var json = JsonParser.parseString("{\"x\":[1,2]}");
        var jsonBack = (JsonElement) OPS.getCustom(JsonUtils.JSON_TYPE,
                document(OPS.createCustom(JsonUtils.JSON_TYPE, json)));
        expect("custom.json.roundTrip", json, jsonBack);
        expect("custom.wrongType", true, throwsRuntime(() -> OPS.getCustom(JsonUtils.JSON_TYPE, nbt)));

        // a tag type defined by a codec alone: the codec is the payload
        var point = new Point(3, -7);
        var pointCarrier = OPS.createCustom(pointType(), point);
        expect("custom.tag.point", point, OPS.getCustom(pointType(), document(pointCarrier)));

        // a binary-mode payload travels as its byte array
        expect("custom.binary.roundTrip", "payload",
                OPS.getCustom(binaryType(), document(OPS.createCustom(binaryType(), "payload"))));
        expect("custom.binary.isByteArray", true,
                ((CompoundTag) OPS.createCustom(binaryType(), "payload")).get("$payload") instanceof net.minecraft.nbt.ByteArrayTag);

        // a value the Java carrier built is understood as the same wrapper
        var javaCustom = JavaValueOps.INSTANCE.createCustom(NbtUtil.TAG_TYPE, tag);
        var javaBack = (CompoundTag) OPS.getCustom(NbtUtil.TAG_TYPE, OPS.toNbt(javaCustom));
        expect("custom.javaCarrier.int", 1, javaBack.getInt("a"));
    }

    private static CustomTypes.Type<Point> POINT_TYPE;

    private static CustomTypes.Type<String> BINARY_TYPE;

    private static CustomTypes.Type<Point> pointType() {
        if (POINT_TYPE == null) {
            POINT_TYPE = CustomTypes.Type.tag("datasynclib:test_nbt_point", Codec.INT.listOf().xmap(
                    list -> new Point(list.get(0), list.get(1)),
                    point -> List.of(point.x(), point.y()))).build();
        }
        return POINT_TYPE;
    }

    private static CustomTypes.Type<String> binaryType() {
        if (BINARY_TYPE == null) {
            BINARY_TYPE = CustomTypes.Type.<String>binary("datasynclib:test_nbt_binary")
                    .write((value, buffer) -> JavaValueOps.writeString(buffer, value))
                    .read(JavaValueOps::readString)
                    .build();
        }
        return BINARY_TYPE;
    }

    record Point(int x, int y) {
    }

    private void converters() {
        var uuid = UUID.fromString("12345678-1234-5678-1234-567812345678");
        // no SELF: the registered converter writes the long pair as a long array
        var carrier = OPS.toNbt(uuid);
        expect("converter.isLongArray", true, carrier instanceof net.minecraft.nbt.LongArrayTag);
        expect("converter.back", uuid, OPS.getSelf(OPS.fromBytes(OPS.toBytes(uuid)), UUID.class));
    }

    /**
     * {@code toBytes} is an ordinary NBT tag stream — the tag-type byte first — so a truncated
     * payload fails instead of being read past.
     */
    private void binaryForm() {
        var scalar = OPS.toBytes(OPS.createInt(1234567));
        expect("bytes.scalar.tagType", (byte) Tag.TAG_INT, scalar[0]);
        expect("bytes.scalar.roundTrip", 1234567, OPS.getInt(OPS.fromBytes(scalar)));

        var map = new LinkedHashMap<String, Object>();
        map.put("a", OPS.createInt(1));
        map.put("b", OPS.createString("two"));
        var container = OPS.toBytes(OPS.createStringMap(map));
        var containerBack = OPS.getStringMap(OPS.fromBytes(container));
        expect("bytes.container.a", 1, OPS.getInt(containerBack.get("a")));
        expect("bytes.container.b", "two", OPS.getString(containerBack.get("b")));
        expect("bytes.container.tagType", (byte) Tag.TAG_COMPOUND, container[0]);

        var payload = OPS.toBytes(OPS.createCustom(NbtUtil.TAG_TYPE, tag()));
        expect("bytes.custom.roundTrip", 1,
                ((CompoundTag) OPS.getCustom(NbtUtil.TAG_TYPE, OPS.fromBytes(payload))).getInt("a"));

        expect("bytes.truncated", true, throwsRuntime(() -> OPS.fromBytes(new byte[]{Tag.TAG_INT, 0})));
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
        var holder = new JsonValueOpsTests.Holder();
        var manager = holder.getFieldDataManager();
        var tag = (CompoundTag) OPS.toNbt(manager.writeToValue(OPS));
        var target = new JsonValueOpsTests.Holder();
        target.getFieldDataManager().readFromValue(tag, OPS);

        log("holder tag: " + tag);
        expect("holder.nbt.energy", true, tag.getAsString().contains("energy:1234567"));
        expect("holder.nbt.name", true, tag.getAsString().contains("machineId:\"gtceu.machine.electric_furnace\""));
        expect("holder.nbt.arrayShape", true, OPS.getIntArray(tag.get("inputs")).length == 5);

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
        expect("self.rejected", true, throwsRuntime(() -> OPS.toNbt(new Object())));
        expect("self.typeId", ValueOps.Type.SELF, OPS.getTypeId(new Object()));
        // a plain Java value is accepted on the way out: it becomes the tag it is
        expect("plain.int", 5, OPS.getInt(OPS.toNbt(5)));
    }

    // ---------------------------------------------------------------- harness

    /**
     * The tag's bytes, then the tag read back — the pair every round-trip check uses.
     */
    private static Object document(Object value) {
        return OPS.fromBytes(OPS.toBytes(value));
    }

    private static CompoundTag tag() {
        var tag = new CompoundTag();
        tag.putInt("a", 1);
        tag.putString("b", "two");
        return tag;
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
}
