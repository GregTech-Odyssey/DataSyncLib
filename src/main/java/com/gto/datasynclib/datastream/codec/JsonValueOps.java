package com.gto.datasynclib.datastream.codec;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.gto.datasynclib.util.JsonUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@link ValueOps} carrier over <strong>Gson's {@link JsonElement}</strong>: a value is a JSON
 * tree, exactly the "another carrier (NBT, JSON, a wrapper type)" extension point
 * {@link ValueOps} documents, so every {@link ValueCodec} and every {@code DataSyncCodec} runs
 * unchanged and its output can be read as JSON.
 *
 * <p>Its use is the JSON view of a value — dumping a holder's save so it can be read, diffed or
 * hand-edited, moving a value between systems, or handing a codec a JSON tree — not the save file
 * itself: the persisted format stays {@link JavaValueOps}, which is byte-for-byte reproducible and
 * keeps the type ids. The two therefore differ in three places, all deliberate:</p>
 *
 * <ul>
 *   <li>{@link #toJson(Object)} / {@link #fromJson(String)} are the <em>text</em> pair, for a person or
 *       another program; {@link #toBytes(Object)} / {@link #fromBytes(byte[])} are the <strong>compact
 *       binary form</strong> of the same tree, exactly what {@link JsonUtils#write} writes — a kind
 *       byte, then the body — so a byte boundary costs no JSON text, no UTF-8 conversion and no
 *       parsing. The generic default's "id + payload" layout is not used, because it would add a byte
 *       this format has no use for.</li>
 *   <li>{@link #writeValue(Object, ByteBuf)} / {@link #readValue(ByteBuf)} are the same binary
 *       payload written straight into a byte stream, for code that nests one value after another
 *       ({@code ByteBufCodecs}, {@code FileUtil}): the format is self-delimiting, so no length frame is
 *       added around it.</li>
 *   <li>A value this carrier cannot represent — anything that is not a {@link JsonElement} and has no
 *       {@link ValueConverters.Converter} — is refused with a clear message instead of falling back
 *       to Java serialization. JSON has no {@code SELF}; a converter is the way in.</li>
 * </ul>
 *
 * <h3>JSON is weakly typed, and the carrier says so</h3>
 * <p>JSON has one number type, no {@code char}, no byte/short distinction and no key type beyond
 * strings. The values this carrier <em>builds</em> keep their Java wrapper ({@code createByte}
 * stores a {@link Byte}, {@code createInt} an {@link Integer}, …), so their {@link #getTypeId(Object)
 * type id} is exact in memory. Once a document has been written and parsed again, a number is a
 * {@code LazilyParsedNumber} and the type has to be inferred from its text: an integer reports
 * {@code INT} when it fits an {@code int} and {@code LONG} otherwise, a decimal reports
 * {@code DOUBLE}. Readers coerce — {@code getInt} accepts any integral number in range — because the
 * codec that knows the declared type is what restores the exact value. For the same reason the
 * {@code isXxx} predicates overlap: a JSON array is a list <em>and</em> may be a valid byte/int/long
 * array, a one-character string is a string <em>and</em> a char, and an object of numeric keys is a
 * string map <em>and</em> an int/long map. They answer "could this be read as that", which is what a
 * validating caller asks.</p>
 *
 * <p>{@code char} travels as a one-character string (a number would read back as a number), and a
 * primitive array is a JSON array of numbers; {@link #getTypeId(Object)} reports the container as
 * {@code LIST}, since the element type is not recoverable from the document. {@code SELF} never
 * occurs: a value without a converter is an error on the way out and cannot appear on the way in.</p>
 *
 * <p>The document's shape is the codecs' shape, not a mapping of the Java types: a field declared as
 * a Java {@code Map} is written by its codec as the alternating key/value list the Data format uses,
 * so it appears as a JSON array — a {@code STRING_MAP} value is what appears as a JSON object. Object
 * member order is the carrier map's iteration order (the manager builds a {@code HashMap}), not the
 * field order, so two documents of the same holder can differ in order while being equal.</p>
 *
 * <h3>Custom payloads</h3>
 * <p>A <strong>tag-mode</strong> {@code CustomTypes} payload travels in a three-element array:</p>
 * <pre>{@code
 * ["$custom", 3, {"x": [1, 2, 3]}]
 * }</pre>
 * <p>The first element is the marker, the second the registered {@link CustomTypes.Type#id() id} and
 * the third the value the payload's DFU codec writes for JSON — an NBT compound appears as a JSON
 * object, a mod's record codec as its fields. An array rather than an object: the wrapper is written
 * for every payload a value carries, and a two-key {@link JsonObject} costs a hash map, its nodes and
 * two key lookups where an array is one list. The marker is what keeps the shape from colliding with
 * an ordinary list — a bare {@code [id, payload]} would be read as custom for every mixed two-element
 * list a codec writes (an {@code instanceAsValue} field, an int-keyed map entry), so only
 * {@code ["$custom", <int>, <anything>]} is reserved.</p>
 *
 * <p>A <strong>binary-mode</strong> payload is deliberately <em>not</em> representable: its bytes are
 * the format a binary carrier writes to disk, not a value a document can show, and rendering them as
 * an opaque base64 string would put a blob in front of the person the document is for. Encoding such
 * a value throws with a message naming both ways out: register the payload as a tag type to make it
 * visible, or keep it with {@link JavaValueOps}, which is what stores it anyway.</p>
 *
 * <h3>Example</h3>
 * <pre>{@code
 * var json = JsonValueOps.INSTANCE.toJson(manager.writeToValue(JsonValueOps.INSTANCE));
 * // {"energy":1234567,"machineId":"gtceu.machine.electric_furnace",...}
 * var data = JsonValueOps.INSTANCE.fromJson(json);
 * manager.readFromValue(data, JsonValueOps.INSTANCE);
 * }</pre>
 *
 * <p>The carrier is stateless, so {@link #INSTANCE} is the whole implementation.</p>
 */
public final class JsonValueOps implements ValueOps {

    /**
     * The carrier: a JSON tree, with a Java wrapper for a value it builds itself and
     * {@link JsonNull#INSTANCE} for absence.
     */
    public static final JsonValueOps INSTANCE = new JsonValueOps();

    /**
     * The marker a custom payload's array starts with — the carrier's one reserved shape, see the
     * class documentation. The type id follows it, then the tag value the payload's codec writes.
     */
    private static final String CUSTOM_MARKER = "$custom";

    private JsonValueOps() {
    }

    // ==================== The JSON form ====================

    /**
     * Encodes {@code value} as a JSON document: the carrier tree {@code value} is, or — for a value
     * of another carrier or a plain Java value — the tree the carrier builds for it. A value with no
     * {@link ValueConverters.Converter} is refused.
     *
     * @param value the value to encode
     * @return compact JSON text
     * @throws IllegalArgumentException if a value cannot be represented as JSON
     */
    public String toJson(Object value) {
        return element(value).toString();
    }

    /**
     * Parses a JSON document back into a carrier value.
     *
     * @param json the JSON text
     * @return a {@link JsonElement} — {@link JsonNull#INSTANCE} for {@code "null"}
     * @throws com.google.gson.JsonSyntaxException if the text is not JSON
     */
    public JsonElement fromJson(String json) {
        return JsonParser.parseString(json);
    }

    /**
     * The value as its <strong>compact binary form</strong> — exactly what
     * {@link JsonUtils#write(JsonElement, ByteBuf)} writes: a kind byte, then the body, with numbers
     * keeping the width they were built with. No JSON text is produced, so a byte boundary costs no
     * serialization to a {@code String}, no UTF-8 conversion and no parsing on the way back; use
     * {@link #toJson(Object)} when a person or another program has to read it.
     */
    @Override
    public byte[] toBytes(Object value) {
        var element = element(value);
        var buffer = Unpooled.buffer(capacityHint(element));
        try {
            JsonUtils.write(element, buffer);
            var bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } finally {
            buffer.release();
        }
    }

    /**
     * Reads a {@link #toBytes(Object)} payload back.
     */
    @Override
    public JsonElement fromBytes(byte[] bytes) {
        var buffer = Unpooled.wrappedBuffer(bytes);
        try {
            return JsonUtils.read(buffer);
        } finally {
            buffer.release();
        }
    }

    /**
     * Writes one value into a byte stream in its compact binary form — the same payload
     * {@link #toBytes(Object)} returns. That format is self-delimiting (every container and every
     * string carries its own length), so nothing is framed around it and the next value can follow
     * immediately: this is what {@code ByteBufCodecs} and {@code FileUtil} need when they nest a
     * non-stream codec in a byte buffer.
     */
    @Override
    public void writeValue(Object value, ByteBuf stream) {
        JsonUtils.write(element(value), stream);
    }

    /**
     * Reads a {@link #writeValue(Object, ByteBuf)} payload back.
     */
    @Override
    public JsonElement readValue(ByteBuf stream) {
        return JsonUtils.read(stream);
    }

    /**
     * The binary payload is a kind byte and a compact body, so its size follows the tree: an object
     * or an array is a count plus its entries, a scalar a few bytes. Deliberately pessimistic — one
     * allocation up front is cheaper than growing — and capped, so a huge tree reserves only a
     * prefix.
     */
    @Override
    public int initialCapacity(Object value) {
        var element = elementOrNull(value);
        return element == null ? 256 : capacityHint(element);
    }

    private static int capacityHint(JsonElement element) {
        final int limit = 256;
        return switch (element) {
            case JsonObject object -> 16 + Math.min(object.size(), limit) * 16;
            case JsonArray array -> 8 + Math.min(array.size(), limit) * 8;
            case JsonPrimitive ignored -> 32;
            default -> 16;
        };
    }

    // ==================== Type inspection ====================

    @Override
    public boolean isNull(Object data) {
        // JsonNull is this carrier's null; a Java null and the library's Null marker are accepted too
        return data == null || data == JsonNull.INSTANCE || data == Null.INSTANCE;
    }

    @Override
    public boolean isBoolean(Object data) {
        return switch (data) {
            case null -> false;
            case Null ignored -> false;
            case JsonPrimitive primitive -> primitive.isBoolean()
                    || primitive.isNumber() && isIntegral(primitive) && bit(primitive) >= 0;
            default -> false;
        };
    }

    @Override
    public boolean isByte(Object data) {
        return integralInRange(data, Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public boolean isShort(Object data) {
        return integralInRange(data, Short.MIN_VALUE, Short.MAX_VALUE);
    }

    @Override
    public boolean isChar(Object data) {
        return data instanceof JsonPrimitive primitive && primitive.isString() && primitive.getAsString().length() == 1;
    }

    @Override
    public boolean isInt(Object data) {
        return integralInRange(data, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public boolean isLong(Object data) {
        return integralInRange(data, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public boolean isFloat(Object data) {
        return isNumber(data);
    }

    @Override
    public boolean isDouble(Object data) {
        // JSON has one number type; every number is readable as a double
        return isNumber(data);
    }

    @Override
    public boolean isString(Object data) {
        return data instanceof JsonPrimitive primitive && primitive.isString();
    }

    @Override
    public boolean isByteArray(Object data) {
        return arrayOf(data, Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public boolean isIntArray(Object data) {
        return arrayOf(data, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public boolean isLongArray(Object data) {
        return arrayOf(data, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public boolean isList(Object data) {
        return data instanceof JsonArray array && !isCustom(array);
    }

    @Override
    public boolean isStringMap(Object data) {
        return data instanceof JsonObject;
    }

    @Override
    public boolean isIntMap(Object data) {
        return objectOf(data, false);
    }

    @Override
    public boolean isLongMap(Object data) {
        return objectOf(data, true);
    }

    @Override
    public boolean isSelf(Object data) {
        return getTypeId(data) == Type.SELF;
    }

    @Override
    public boolean isCustom(Object data) {
        return data instanceof JsonArray array && isCustom(array);
    }

    @Override
    public int getCustomId(Object data) {
        if (data instanceof JsonArray array) {
            var id = customId(array);
            if (id != null) return id;
        }
        throw notA("a custom value", data);
    }

    @Override
    public byte getTypeId(Object data) {
        return switch (data) {
            case null -> Type.NULL;
            case Null ignored -> Type.NULL;
            case JsonNull ignored -> Type.NULL;
            case JsonPrimitive primitive -> primitiveTypeId(primitive);
            case JsonArray array -> isCustom(array) ? Type.CUSTOM : Type.LIST;
            case JsonObject ignored -> Type.STRING_MAP;
            // a plain Java value is classified directly — getTypeId must not build a tree to name one
            case Boolean ignored -> Type.BOOLEAN;
            case Byte ignored -> Type.BYTE;
            case Short ignored -> Type.SHORT;
            case Character ignored -> Type.STRING;
            case Integer ignored -> Type.INT;
            case Long ignored -> Type.LONG;
            case Float ignored -> Type.FLOAT;
            case Double ignored -> Type.DOUBLE;
            case String ignored -> Type.STRING;
            case byte[] ignored -> Type.BYTE_ARRAY;
            case int[] ignored -> Type.INT_ARRAY;
            case long[] ignored -> Type.LONG_ARRAY;
            case List<?> ignored -> Type.LIST;
            case Int2ObjectMap<?> ignored -> Type.INT_MAP;
            case Long2ObjectMap<?> ignored -> Type.LONG_MAP;
            case Map<?, ?> ignored -> Type.STRING_MAP;
            // a value only a converter can carry: name the payload it produces, else SELF
            default -> {
                var converted = elementOrNull(data);
                yield converted == null ? Type.SELF : getTypeId(converted);
            }
        };
    }

    // ==================== Creation ====================

    @Override
    public JsonNull createNull() {
        return JsonNull.INSTANCE;
    }

    @Override
    public JsonPrimitive createBoolean(boolean value) {
        return new JsonPrimitive(value);
    }

    @Override
    public JsonPrimitive createByte(byte value) {
        return new JsonPrimitive(Byte.valueOf(value));
    }

    @Override
    public JsonPrimitive createShort(short value) {
        return new JsonPrimitive(Short.valueOf(value));
    }

    @Override
    public JsonPrimitive createChar(char value) {
        // a one-character string: as a number it would read back as a number, and JSON has no char
        return new JsonPrimitive(Character.valueOf(value));
    }

    @Override
    public JsonPrimitive createInt(int value) {
        return new JsonPrimitive(Integer.valueOf(value));
    }

    @Override
    public JsonPrimitive createLong(long value) {
        return new JsonPrimitive(Long.valueOf(value));
    }

    @Override
    public JsonPrimitive createFloat(float value) {
        return new JsonPrimitive(Float.valueOf(value));
    }

    @Override
    public JsonPrimitive createDouble(double value) {
        return new JsonPrimitive(Double.valueOf(value));
    }

    @Override
    public JsonPrimitive createString(String value) {
        return new JsonPrimitive(value);
    }

    @Override
    public JsonArray createByteArray(byte[] value) {
        var array = new JsonArray(value.length);
        for (var element : value) array.add(new JsonPrimitive(Byte.valueOf(element)));
        return array;
    }

    @Override
    public JsonArray createIntArray(int[] value) {
        var array = new JsonArray(value.length);
        for (var element : value) array.add(new JsonPrimitive(Integer.valueOf(element)));
        return array;
    }

    @Override
    public JsonArray createLongArray(long[] value) {
        var array = new JsonArray(value.length);
        for (var element : value) array.add(new JsonPrimitive(Long.valueOf(element)));
        return array;
    }

    @Override
    public JsonArray createList(List<Object> elements) {
        var array = new JsonArray(elements.size());
        for (var element : elements) array.add(element(element));
        return array;
    }

    @Override
    public JsonObject createStringMap(Map<String, Object> entries) {
        var object = new JsonObject();
        entries.forEach((key, value) -> object.add(key, element(value)));
        return object;
    }

    @Override
    public JsonObject createIntMap(Int2ObjectMap<Object> entries) {
        var object = new JsonObject();
        entries.forEach((key, value) -> object.add(Integer.toString(key), element(value)));
        return object;
    }

    @Override
    public JsonObject createLongMap(Long2ObjectMap<Object> entries) {
        var object = new JsonObject();
        entries.forEach((key, value) -> object.add(Long.toString(key), element(value)));
        return object;
    }

    @Override
    public <V> JsonArray createCustom(CustomTypes.Type<V> type, V value) {
        if (!type.isTag()) {
            throw notHuman(type, "be written");
        }
        var array = new JsonArray(3);
        array.add(CUSTOM_MARKER);
        array.add(type.id());
        array.add(encode(type, value));
        return array;
    }

    /**
     * A binary-mode payload has no human-readable form: its bytes are a disk format, not a value a
     * document can show. The message names both ways out — the binary carrier keeps it, a tag type
     * makes it visible.
     */
    private static IllegalArgumentException notHuman(CustomTypes.Type<?> type, String what) {
        return new IllegalArgumentException("The custom payload type " + type.id()
                + " is binary-mode, so it cannot " + what + " as JSON: a binary payload is the disk"
                + " format, not a document value. Register the payload as a tag type"
                + " (CustomTypes.Type.tag(id, codec)) to see it here, or keep it with JavaValueOps.");
    }

    /**
     * The third element of a tag payload's array: what its codec writes for JSON, or an error naming
     * the type when the codec cannot produce JSON (a payload that only exists in its own tag family).
     */
    private static <V> JsonElement encode(CustomTypes.Type<V> type, V value) {
        var codec = type.codec();
        if (codec == null) {
            throw new IllegalStateException("The tag payload type " + type.id() + " has no codec");
        }
        var encoded = codec.encodeStart(JsonOps.INSTANCE, value);
        return encoded.result().orElseThrow(() -> new IllegalArgumentException(
                "The tag payload of type " + type.id() + " cannot be written as JSON: " + message(encoded)));
    }


    private static String message(DataResult<?> result) {
        return result.error().map(DataResult.PartialResult::message).orElse("unknown error");
    }

    // ==================== Reads ====================

    @Override
    public boolean getBoolean(Object data) {
        if (data instanceof JsonPrimitive primitive) {
            if (primitive.isBoolean()) return primitive.getAsBoolean();
            if (primitive.isNumber() && isIntegral(primitive)) {
                var value = bit(primitive);
                if (value == 0) return false;
                if (value == 1) return true;
            }
        }
        throw notA("a boolean", data);
    }

    @Override
    public byte getByte(Object data) {
        return (byte) integral(data, "a byte", Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public short getShort(Object data) {
        return (short) integral(data, "a short", Short.MIN_VALUE, Short.MAX_VALUE);
    }

    @Override
    public char getChar(Object data) {
        if (data instanceof JsonPrimitive primitive && primitive.isString() && primitive.getAsString().length() == 1) {
            return primitive.getAsString().charAt(0);
        }
        throw notA("a char (a one-character string)", data);
    }

    @Override
    public int getInt(Object data) {
        return (int) integral(data, "an int", Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public long getLong(Object data) {
        return integral(data, "a long", Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public float getFloat(Object data) {
        return (float) real(data, "a float");
    }

    @Override
    public double getDouble(Object data) {
        return real(data, "a double");
    }

    @Override
    public String getString(Object data) {
        if (data instanceof JsonPrimitive primitive && primitive.isString()) return primitive.getAsString();
        throw notA("a string", data);
    }

    @Override
    public byte[] getByteArray(Object data) {
        var array = requireArray(data, "a byte array");
        var bytes = new byte[array.size()];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) integral(array.get(i), "a byte", Byte.MIN_VALUE, Byte.MAX_VALUE);
        return bytes;
    }

    @Override
    public int[] getIntArray(Object data) {
        var array = requireArray(data, "an int array");
        var ints = new int[array.size()];
        for (int i = 0; i < ints.length; i++) ints[i] = (int) integral(array.get(i), "an int", Integer.MIN_VALUE, Integer.MAX_VALUE);
        return ints;
    }

    @Override
    public long[] getLongArray(Object data) {
        var array = requireArray(data, "a long array");
        var longs = new long[array.size()];
        for (int i = 0; i < longs.length; i++) longs[i] = integral(array.get(i), "a long", Long.MIN_VALUE, Long.MAX_VALUE);
        return longs;
    }

    /**
     * A JSON array as a {@code List}. The carrier container is a {@link JsonArray}, which is not a
     * {@link List}, so this is a copy (unlike {@link JavaValueOps}, whose carrier <em>is</em> the
     * Java collection) — the elements are the array's own carrier values.
     */
    @Override
    public List<Object> getList(Object data) {
        var array = requireArray(data, "a list");
        if (isCustom(array)) throw notA("a list", data);
        var list = new ArrayList<Object>(array.size());
        array.forEach(list::add);
        return list;
    }

    /**
     * A JSON object as a {@code Map} — a copy, for the same reason as {@link #getList(Object)}.
     */
    @Override
    public Map<String, Object> getStringMap(Object data) {
        var object = requireObject(data, "a string map");
        var map = new LinkedHashMap<String, Object>(object.size());
        object.entrySet().forEach(entry -> map.put(entry.getKey(), entry.getValue()));
        return map;
    }

    @Override
    public Int2ObjectMap<Object> getIntMap(Object data) {
        var object = requireObject(data, "an int map");
        var map = new Int2ObjectOpenHashMap<Object>(object.size());
        object.entrySet().forEach(entry -> map.put(intKey(entry.getKey()), entry.getValue()));
        return map;
    }

    @Override
    public Long2ObjectMap<Object> getLongMap(Object data) {
        var object = requireObject(data, "a long map");
        var map = new Long2ObjectOpenHashMap<Object>(object.size());
        object.entrySet().forEach(entry -> map.put(longKey(entry.getKey()), entry.getValue()));
        return map;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <V> V getCustom(CustomTypes.Type<V> type, Object data) {
        var array = requireArray(data, "a custom value");
        var id = customId(array);
        if (id == null) throw notA("a custom value", data);
        if (id != type.id()) {
            throw new IllegalArgumentException("The value is a custom payload of type " + id
                    + ", not the requested type " + type.id());
        }
        if (!type.isTag()) {
            throw notHuman(type, "be read");
        }
        var codec = type.codec();
        if (codec == null) {
            throw new IllegalStateException("The tag payload type " + id + " has no codec");
        }
        var decoded = codec.parse(JsonOps.INSTANCE, array.get(2));
        return decoded.result().orElseThrow(() -> new IllegalArgumentException(
                "The tag payload of type " + id + " cannot be read from JSON: " + message(decoded)));
    }

    // ==================== The carrier conversion ====================

    /**
     * The JSON element for {@code value}: the value itself if it already is one, the tree a plain Java
     * value would be ({@code Integer}, {@code String}, {@code List}, {@code Map}, the primitive
     * arrays, …), or the payload of the {@link ValueConverters.Converter} registered for its class.
     *
     * @throws IllegalArgumentException if the value is none of those — a JSON carrier has no SELF
     *                                  fallback, so an unregistered class cannot be stored
     */
    private JsonElement element(Object value) {
        var element = elementOrNull(value);
        if (element != null) return element;
        throw new IllegalArgumentException("A " + describe(value)
                + " is not a JSON value and no ValueConverters.Converter is registered for it;"
                + " register one, or store it with JavaValueOps");
    }

    /**
     * {@link #element(Object)} for a value that is already known to be representable, {@code null}
     * when it is not — the two callers that must ask rather than throw are {@link #getTypeId(Object)}
     * (which reports {@code SELF}) and {@link #element(Object)} itself.
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private JsonElement elementOrNull(Object value) {
        return switch (value) {
            case null -> JsonNull.INSTANCE;
            case Null ignored -> JsonNull.INSTANCE;
            case JsonElement element -> element;
            case Boolean booleanValue -> new JsonPrimitive(booleanValue);
            case Character character -> new JsonPrimitive(character);
            case Number number -> new JsonPrimitive(number);
            case String string -> new JsonPrimitive(string);
            case byte[] bytes -> createByteArray(bytes);
            case int[] ints -> createIntArray(ints);
            case long[] longs -> createLongArray(longs);
            case Int2ObjectMap<?> entries -> createIntMap((Int2ObjectMap<Object>) entries);
            case Long2ObjectMap<?> entries -> createLongMap((Long2ObjectMap<Object>) entries);
            // built in one pass: an intermediate map or list would be a second allocation and a second
            // walk for a tree that is copied anyway
            case Map<?, ?> entries -> {
                var object = new JsonObject();
                entries.forEach((key, entryValue) -> {
                    if (!(key instanceof String string)) {
                        throw new IllegalArgumentException("A JSON object's keys are strings, not a "
                                + describeStatic(key));
                    }
                    object.add(string, element(entryValue));
                });
                yield object;
            }
            case List<?> elements -> {
                var array = new JsonArray(elements.size());
                for (var item : elements) array.add(element(item));
                yield array;
            }
            // a custom value the other carrier holds: the same payload array this one builds
            case JavaValueOps.Custom custom -> customOf(custom);
            default -> converted(value);
        };
    }

    /**
     * The payload of the converter registered for {@code value}, or {@code null} when there is none.
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private JsonElement converted(Object value) {
        var converter = ValueConverters.converterOf(value);
        if (converter == null) return null;
        var payload = ((ValueConverters.Converter<Object>) converter).toPayload(this, value);
        if (payload == value || converter.type().isInstance(payload)) {
            throw new IllegalStateException("The converter for " + converter.type().getName()
                    + " produced a " + describe(payload) + ", which it would convert again");
        }
        return element(payload);
    }

    /**
     * The {@link JavaValueOps.Custom} of the other carrier as this carrier's custom payload array — what
     * makes {@code toJson} accept a value the Java carrier built without going through a codec.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private JsonArray customOf(JavaValueOps.Custom custom) {
        return createCustom((CustomTypes.Type) custom.type(), custom.value());
    }


    // ==================== Type classification ====================

    private static byte primitiveTypeId(JsonPrimitive primitive) {
        if (primitive.isBoolean()) return Type.BOOLEAN;
        if (primitive.isString()) return Type.STRING;
        var number = primitive.getAsNumber();
        return switch (number) {
            case Byte ignored -> Type.BYTE;
            case Short ignored -> Type.SHORT;
            case Integer ignored -> Type.INT;
            case Long ignored -> Type.LONG;
            case Float ignored -> Type.FLOAT;
            case Double ignored -> Type.DOUBLE;
            // a parsed number (LazilyParsedNumber) or a type JSON has no id for: narrow by its text
            default -> {
                var text = primitive.getAsString();
                if (text.indexOf('.') >= 0 || text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
                    yield Type.DOUBLE;
                }
                yield BigInteger.valueOf(primitive.getAsLong()).bitLength() < 32 ? Type.INT : Type.LONG;
            }
        };
    }

    private static boolean isNumber(Object data) {
        return data instanceof JsonPrimitive primitive && primitive.isNumber();
    }

    private static boolean isIntegral(JsonPrimitive primitive) {
        if (!primitive.isNumber()) return false;
        return switch (primitive.getAsNumber()) {
            case Byte ignored -> true;
            case Short ignored -> true;
            case Integer ignored -> true;
            case Long ignored -> true;
            case BigInteger ignored -> true;
            case Float value -> !value.isNaN() && !value.isInfinite() && value == Math.rint(value);
            case Double value -> !value.isNaN() && !value.isInfinite() && value == Math.rint(value);
            case BigDecimal value -> value.signum() == 0 || value.stripTrailingZeros().scale() <= 0;
            // LazilyParsedNumber and anything else: the text decides
            default -> {
                var text = primitive.getAsString();
                yield text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0;
            }
        };
    }

    private static boolean integralInRange(Object data, long min, long max) {
        if (!(data instanceof JsonPrimitive primitive) || !primitive.isNumber() || !isIntegral(primitive)) {
            return false;
        }
        try {
            var value = primitive.getAsLong();
            return value >= min && value <= max;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean arrayOf(Object data, long min, long max) {
        if (!(data instanceof JsonArray array)) return false;
        for (var element : array) {
            if (!integralInRange(element, min, max)) return false;
        }
        return true;
    }

    private static boolean objectOf(Object data, boolean longKeys) {
        if (!(data instanceof JsonObject object)) return false;
        for (var key : object.keySet()) {
            try {
                if (longKeys) Long.parseLong(key);
                else Integer.parseInt(key);
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * The integral value of a {@code 0}/{@code 1} boolean-shaped number, or {@code -1} when it is
     * neither — {@link #isBoolean(Object)} and {@link #getBoolean(Object)} share the test.
     */
    private static long bit(JsonPrimitive primitive) {
        try {
            var value = primitive.getAsLong();
            return value == 0 || value == 1 ? value : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ==================== Read helpers ====================

    private static JsonPrimitive requireNumber(Object data, String expected) {
        if (data instanceof JsonPrimitive primitive && primitive.isNumber()) return primitive;
        throw notA(expected, data);
    }

    private static JsonArray requireArray(Object data, String expected) {
        if (data instanceof JsonArray array) return array;
        throw notA(expected, data);
    }

    private static JsonObject requireObject(Object data, String expected) {
        if (data instanceof JsonObject object) return object;
        throw notA(expected, data);
    }

    private static long integral(Object data, String expected, long min, long max) {
        var primitive = requireNumber(data, expected);
        if (!isIntegral(primitive)) throw notA(expected, data);
        try {
            var value = primitive.getAsLong();
            if (value < min || value > max) throw notA(expected, data);
            return value;
        } catch (NumberFormatException e) {
            throw notA(expected, data);
        }
    }

    private static double real(Object data, String expected) {
        var primitive = requireNumber(data, expected);
        try {
            return primitive.getAsDouble();
        } catch (NumberFormatException e) {
            throw notA(expected, data);
        }
    }

    private static int intKey(String key) {
        try {
            return Integer.parseInt(key);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("A JSON object read as an int map has the non-int key '" + key + "'", e);
        }
    }

    private static long longKey(String key) {
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("A JSON object read as a long map has the non-long key '" + key + "'", e);
        }
    }

    // ==================== Custom payloads ====================

    /**
     * Whether {@code array} is the reserved custom-payload shape,
     * {@code ["$custom", <id>, <payload>]} — see the class documentation. The payload's own form
     * (the tag value its codec writes) is the type's business and is checked when it is read.
     */
    private static boolean isCustom(JsonArray array) {
        if (array.size() != 3) return false;
        var marker = array.get(0);
        var id = array.get(1);
        return marker.isJsonPrimitive() && marker.getAsJsonPrimitive().isString()
                && CUSTOM_MARKER.equals(marker.getAsString())
                && id.isJsonPrimitive() && id.getAsJsonPrimitive().isNumber();
    }

    /**
     * The id of the custom payload {@code array} carries, or {@code null} when it is not one.
     */
    @Nullable
    private static Integer customId(JsonArray array) {
        if (!isCustom(array)) return null;
        try {
            return array.get(1).getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return null;
        }
    }

    // ==================== Diagnostics ====================

    private static IllegalArgumentException notA(String expected, Object data) {
        return new IllegalArgumentException("Not " + expected + ": " + describeStatic(data));
    }

    @Override
    public String describe(Object data) {
        return describeStatic(data);
    }

    private static String describeStatic(Object data) {
        if (data == null || data == JsonNull.INSTANCE) return "null";
        if (data instanceof JsonElement element) return element.toString();
        return data.getClass().getName();
    }
}
