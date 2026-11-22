package com.gto.datasynclib.datastream.codec;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import lombok.experimental.UtilityClass;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The registry of <strong>custom value types</strong>: the escape hatch that lets the library bolt its own
 * payload formats onto the carrier as {@link ValueOps.Type#CUSTOM}, without the type set having to know
 * anything about them.
 *
 * <p>A {@link Type} is an id plus one of <strong>two payload modes</strong>. The mode says what the
 * payload <em>is</em>, and each carrier picks the form it can write:</p>
 * <ul>
 *   <li><strong>{@link #builder(int) Binary mode}</strong> — the payload is a byte format, defined by
 *       the type's own {@code write}/{@code read} pair. It is the native form of a binary carrier:
 *       {@link JavaValueOps} writes the id and hands the stream to the type. This is what a payload
 *       the library has a hand-written encoding for uses — and what an old registration keeps as is.</li>
 *   <li><strong>{@link #tag(int, Codec) Tag mode}</strong> — the payload is a <em>tag</em>: a value of
 *       Mojang's {@link DynamicOps} world, defined by a DFU {@link Codec} (an NBT tag, a JSON element,
 *       a record codec, …). The codec is the payload's authority: a tag carrier encodes it with its own
 *       ops, so {@link JsonValueOps} writes the value into the document instead of wrapping bytes in
 *       base64. The binary carrier still has to store it, so a tag type also has a byte form: the codec
 *       encoded through {@link JavaOps} — the same bridge {@code ByteBufCodecs} uses — unless the type
 *       overrides {@code write}/{@code read} to keep a format it shipped with. The library's own NBT
 *       and JSON payloads do exactly that, so their files are unchanged.</li>
 * </ul>
 *
 * <p>Either way the payload itself never has to be a carrier value, which is what makes this the place
 * for objects the ops cannot break into primitives (an NBT tag, a {@code JsonElement}, a registry
 * entry). The type is carrier-agnostic: {@link JavaValueOps} writes the id and then hands the stream to
 * the type's byte form, {@link JsonValueOps} writes the id and then the codec's JSON value.</p>
 *
 * <p>The registry is global and keyed by an {@code int} id, which travels on the wire as a
 * {@code VarInt} — so an id, once shipped, belongs to that type forever, and registering two types
 * under one id is an error rather than a silent override. The id-taking builders take the id; the
 * {@code String} ones derive it from a name ({@code name.hashCode()}) so a stable string is enough for
 * the registrations this library writes by hand. The two modes share the id space: a mode is not part
 * of the wire format, so a type that switched modes keeps its id.</p>
 *
 * <h3>This registry is the library's, not a mod's</h3>
 * <p>An id here is a raw {@code int} in one global table that a save file and the network both carry: the
 * ids below 16 are the library's own payloads already — NBT at {@code 0…2}, JSON at {@code 3…5} — nothing
 * reserves a range for anyone else, a collision is fatal rather than a merge, and an id that has shipped can
 * never be handed back. A payload format is also something every reader has to agree on: a client without the
 * type refuses the value outright instead of degrading, so a private format registered here leaks into the
 * wire format of the whole game.</p>
 *
 * <p>A mod's own object is not a payload the carrier should learn — it is a value, and
 * {@link ValueConverters} is where a value goes: register a {@link ValueConverters.Converter} for the class
 * and it travels as one of the types that already exist, so nothing new enters the format and no id is spent.
 * Reach for {@link CustomTypes} only to teach the carrier a payload it does not have, which so far has meant
 * NBT and JSON. Reading a custom value — {@link ValueOps#isCustom(Object)} and
 * {@link ValueOps#getCustom(CustomTypes.Type, Object)} — stays open to everyone, since those are the
 * library's own payloads coming back.</p>
 *
 * <h3>Examples</h3>
 * <pre>{@code
 * // tag mode: the payload is a tag, defined once by a DFU codec (how the library registers NBT):
 * public static final CustomTypes.Type<Tag> TAG_TYPE = CustomTypes.Type.<Tag>tag(0, NbtUtil.TAG_CODEC)
 *         .write(NbtUtil::write)      // optional: the byte form it shipped with
 *         .read(NbtUtil::read)
 *         .build();
 *
 * // a record carried as a JSON/NBT value, no byte format of its own:
 * public static final CustomTypes.Type<Point> POINT_TYPE =
 *         CustomTypes.Type.tag("mymod:point", Point.CODEC).build();
 *
 * // binary mode: the payload is bytes, with a hand-written encoding:
 * public static final CustomTypes.Type<Bytes> BYTES_TYPE = CustomTypes.Type.binary("mymod:bytes")
 *         .write((value, buf) -> buf.writeBytes(value.data()))
 *         .read(buf -> new Bytes(...))
 *         .build();
 * }</pre>
 */
@UtilityClass
public class CustomTypes {

    private final Int2ObjectOpenHashMap<Type<?>> REGISTRY = new Int2ObjectOpenHashMap<>();

    /**
     * A registered custom type: its wire id and the payload in both forms.
     *
     * <p>Every type has a byte form ({@link #write()}/{@link #read()}) because the binary carrier is
     * the save format; {@link #isTag()} says whether the payload is a tag, and {@link #codec()} then
     * carries the DFU codec a tag carrier writes it with. The two implementations are the modes; a
     * mod builds them through {@link #builder(int)} / {@link #binary(int)} and
     * {@link #tag(int, Codec)}.</p>
     *
     * @param <T> the payload type, which the carrier never inspects
     */
    public sealed interface Type<T> permits Type.Binary, Type.Tagged {

        /**
         * The id written on the wire — unique across the registry, forever.
         */
        int id();

        /**
         * Writes the payload's bytes, without the id prefix.
         */
        BiConsumer<T, ByteBuf> write();

        /**
         * Reads the payload's bytes, positioned right after the id.
         */
        Function<ByteBuf, T> read();

        /**
         * Whether the payload is a tag — see {@link #codec()}.
         */
        default boolean isTag() {
            return false;
        }

        /**
         * The DFU codec that defines a tag payload, or {@code null} in binary mode.
         */
        @Nullable
        default Codec<T> codec() {
            return null;
        }

        /**
         * Binary mode — the payload is a byte format, see the class documentation.
         */
        record Binary<T>(int id, BiConsumer<T, ByteBuf> write, Function<ByteBuf, T> read) implements Type<T> {
        }

        /**
         * Tag mode — the payload is a tag, see the class documentation.
         */
        record Tagged<T>(int id, Codec<T> codec, BiConsumer<T, ByteBuf> write, Function<ByteBuf, T> read)
                implements Type<T> {

            @Override
            public boolean isTag() {
                return true;
            }
        }

        /**
         * A binary-mode builder for the type registered under {@code id} — the mode a payload with a
         * hand-written byte format uses.
         *
         * @apiNote The registry belongs to the library rather than to a mod — see the class documentation. A
         * mod's own object is a {@link ValueConverters.Converter}, which needs no id at all.
         */
        static <T> Builder<T> builder(int id) {
            return new Builder<>(id);
        }

        /**
         * A binary-mode builder whose id is {@code name.hashCode()} — the convenient way to get a stable
         * id from a name, at the cost of the (astronomically unlikely) chance of a collision with another
         * name.
         *
         * @apiNote The registry belongs to the library rather than to a mod — see the class documentation.
         */
        static <T> Builder<T> builder(String name) {
            return new Builder<>(name.hashCode());
        }

        /**
         * The explicit name of {@link #builder(int)}: a payload whose form is bytes.
         */
        static <T> Builder<T> binary(int id) {
            return new Builder<>(id);
        }

        /**
         * The explicit name of {@link #builder(String)}: a payload whose form is bytes.
         */
        static <T> Builder<T> binary(String name) {
            return new Builder<>(name.hashCode());
        }

        /**
         * A tag-mode builder for the type registered under {@code id}: the payload is a tag, defined by
         * {@code codec}. The byte form the binary carrier needs is the codec encoded through
         * {@link JavaOps}, unless {@link TagBuilder#write(BiConsumer)} / {@link TagBuilder#read(Function)}
         * override it.
         */
        static <T> TagBuilder<T> tag(int id, Codec<T> codec) {
            return new TagBuilder<>(id, codec);
        }

        /**
         * A tag-mode builder whose id is {@code name.hashCode()} — see {@link #tag(int, Codec)}.
         */
        static <T> TagBuilder<T> tag(String name, Codec<T> codec) {
            return new TagBuilder<>(name.hashCode(), codec);
        }
    }

    /**
     * A codec for a <strong>tag payload whose home ops is {@code home}</strong> — {@code NbtOps} for an
     * NBT tag, {@code JsonOps} for a JSON element, {@code JavaOps} for the native carrier.
     *
     * <p>On its home ops it hands the value over as is (the payload already is that tag); on any other
     * ops it converts through {@link DynamicOps#convertTo(DynamicOps, Object)}. That conversion is what
     * lets a tag payload cross families — an NBT tag shown in a JSON document, a JSON element stored by
     * the binary carrier — and it is as faithful as the two families allow: JSON has one number type, so
     * an NBT {@code int} comes back as the narrowest Java number that fits it.</p>
     *
     * @param home the ops the payload's values are
     * @param <T>  the payload type
     */
    @SuppressWarnings("unchecked")
    public static <T> Codec<T> tagCodec(DynamicOps<T> home) {
        return new Codec<>() {

            @Override
            public <U> DataResult<Pair<T, U>> decode(DynamicOps<U> ops, U input) {
                try {
                    var value = ops == home ? (T) input : ops.convertTo(home, input);
                    return value == null
                            ? DataResult.error(() -> "The tag payload cannot be read on " + opsName(ops))
                            : DataResult.success(Pair.of(value, input));
                } catch (Throwable e) {
                    return DataResult.error(() -> "The tag payload cannot be read on " + opsName(ops) + ": " + e);
                }
            }

            @Override
            public <U> DataResult<U> encode(T input, DynamicOps<U> ops, U prefix) {
                try {
                    var value = ops == home ? (U) input : home.convertTo(ops, input);
                    return value == null
                            ? DataResult.error(() -> "The tag payload cannot be written on " + opsName(ops))
                            : DataResult.success(value);
                } catch (Throwable e) {
                    return DataResult.error(() -> "The tag payload cannot be written on " + opsName(ops) + ": " + e);
                }
            }

            private String opsName(DynamicOps<?> ops) {
                return ops.getClass().getSimpleName();
            }
        };
    }

    /**
     * Registers {@code type} under its id.
     *
     * @throws IllegalArgumentException if another type already holds that id
     * @apiNote The registry belongs to the library rather than to a mod — see the class documentation. A
     * mod's own object is stored through a {@link ValueConverters.Converter}, which claims nothing in the
     * format.
     */
    public static synchronized void register(Type<?> type) {
        if (REGISTRY.put(type.id(), type) != null) {
            throw new IllegalArgumentException("A custom value type is already registered for id " + type.id());
        }
    }

    /**
     * The type registered under {@code id}, or {@code null} if none is.
     */
    @Nullable
    public static Type<?> type(int id) {
        return REGISTRY.get(id);
    }

    // ==================== The byte form of a tag payload ====================

    /**
     * The default byte form of a tag payload: the codec encoded through {@link JavaOps} and written with
     * {@link JavaValueOps}'s binary form — the bridge {@code ByteBufCodecs} already uses, and one the
     * binary carrier can read back.
     */
    private static <T> BiConsumer<T, ByteBuf> javaForm(int id, Codec<T> codec) {
        return (value, buffer) -> {
            var encoded = codec.encodeStart(JavaOps.INSTANCE, value);
            var carrier = encoded.result().orElseThrow(() -> new IllegalArgumentException(
                    "The tag payload of type " + id + " cannot be encoded for a binary carrier: " + message(encoded)));
            JavaValueOps.INSTANCE.writeValue(carrier, buffer);
        };
    }

    /**
     * The read side of {@link #javaForm(int, Codec)}.
     */
    private static <T> Function<ByteBuf, T> javaFormRead(int id, Codec<T> codec) {
        return buffer -> {
            var carrier = JavaValueOps.INSTANCE.readValue(buffer);
            var decoded = codec.parse(JavaOps.INSTANCE, carrier);
            return decoded.result().orElseThrow(() -> new IllegalArgumentException(
                    "The tag payload of type " + id + " cannot be read back: " + message(decoded)));
        };
    }

    private static String message(DataResult<?> result) {
        return result.error().map(DataResult.PartialResult::message).orElse("unknown error");
    }

    /**
     * Builds a binary-mode {@link Type} and registers it.
     *
     * @param <T> the payload type
     */
    public static final class Builder<T> {

        private final int id;
        private BiConsumer<T, ByteBuf> write;
        private Function<ByteBuf, T> read;

        private Builder(int id) {
            this.id = id;
        }

        /**
         * Sets the payload writer — the id is written by the carrier, not here.
         */
        public Builder<T> write(BiConsumer<T, ByteBuf> write) {
            this.write = write;
            return this;
        }

        /**
         * Sets the payload reader, positioned right after the id.
         */
        public Builder<T> read(Function<ByteBuf, T> read) {
            this.read = read;
            return this;
        }

        /**
         * Registers the type and returns it — globally, and for good: an id that has shipped cannot be
         * handed back. See the class documentation for who should be doing this.
         */
        public Type<T> build() {
            if (write == null || read == null) {
                throw new IllegalStateException("A binary custom value type needs both a writer and a"
                        + " reader (id " + id + " has " + (write == null ? "no writer" : "only a writer") + ")");
            }
            var type = new Type.Binary<>(id, write, read);
            register(type);
            return type;
        }
    }

    /**
     * Builds a tag-mode {@link Type} and registers it.
     *
     * @param <T> the payload type
     */
    public static final class TagBuilder<T> {

        private final int id;
        private final Codec<T> codec;
        private BiConsumer<T, ByteBuf> write;
        private Function<ByteBuf, T> read;

        private TagBuilder(int id, Codec<T> codec) {
            this.id = id;
            this.codec = codec;
        }

        /**
         * Overrides the byte form with a format the type already shipped — the library's own NBT and
         * JSON payloads do, so their files stay byte-for-byte the same.
         */
        public TagBuilder<T> write(BiConsumer<T, ByteBuf> write) {
            this.write = write;
            return this;
        }

        /**
         * Overrides the byte reader; give it together with {@link #write(BiConsumer)}.
         */
        public TagBuilder<T> read(Function<ByteBuf, T> read) {
            this.read = read;
            return this;
        }

        /**
         * Registers the type and returns it. Without an explicit byte form it is the codec encoded
         * through {@link JavaOps}.
         */
        public Type<T> build() {
            if ((write == null) != (read == null)) {
                throw new IllegalStateException("A tag custom value type takes its byte form as a pair;"
                        + " type " + id + " has " + (write == null ? "only a reader" : "only a writer"));
            }
            var writer = write != null ? write : javaForm(id, codec);
            var reader = read != null ? read : javaFormRead(id, codec);
            var type = new Type.Tagged<>(id, codec, writer, reader);
            register(type);
            return type;
        }
    }
}
