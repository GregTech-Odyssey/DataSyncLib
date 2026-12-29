package com.gto.datasynclib;

import com.gto.datasynclib.blockentity.SaveToItem;
import com.gto.datasynclib.blockentity.SaveToItemMetadata;
import com.gto.datasynclib.datastream.codec.JavaValueOps;
import com.gto.datasynclib.field.*;
import com.gto.datasynclib.field.access.*;
import com.gto.datasynclib.field.access.array.*;
import com.gto.datasynclib.field.object.CustomObjCodecField;
import com.gto.datasynclib.field.object.ObjCodecField;
import com.gto.datasynclib.forge.DataSyncEvent;
import com.gto.datasynclib.forge.TagSerializableAccess;
import com.gto.datasynclib.forge.TagSerializableArrayAccess;
import com.gto.datasynclib.network.DataSyncNetwork;
import com.gto.datasynclib.remote.RemoteNetwork;
import com.gto.datasynclib.test.ModBlockEntities;
import com.gto.datasynclib.test.ModBlocks;
import com.gto.datasynclib.test.ModEntityTypes;
import com.gto.datasynclib.test.ModItems;
import com.gto.datasynclib.util.*;
import it.unimi.dsi.fastutil.ints.IntCollection;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.INBTSerializable;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

import static com.gto.datasynclib.FieldDefinitionStorage.*;

/**
 * Main entry point for the DataSyncLib Forge mod.
 *
 * <p>During construction, this class initializes all subsystems in order:
 * <ol>
 *   <li><strong>Codec registry</strong> — every pre-registered codec registers itself while
 *       {@link DataSyncCodec} is class-initialized (primitive-payload types such as
 *       {@code Vec3i}/{@code SectionPos}/{@code AABB} use hand-written codec pairs, and
 *       {@code GlobalPos} is composed with {@code CombinedCodec.composite});
 *       {@link DataSyncCodec#init()} adds the primitive aliases ({@code int.class}, ...) of those
 *       wrapper codecs</li>
 *   <li><strong>Network channel</strong> — {@link DataSyncNetwork#init()} registers
 *       the Forge SimpleChannel and message handlers</li>
 *   <li><strong>Remote call channel</strong> — {@link RemoteNetwork#init()} registers the
 *       independent {@code datasynclib:remote} channel with its two default packets
 *       (block entity / entity targets) for the {@code com.gto.datasynclib.remote} module</li>
 *   <li><strong>Field factories</strong> — registers {@link DataField} factories for
 *       primitive types (exact match) and codec-backed object types (predicate match)</li>
 *   <li><strong>Access factories</strong> — registers factories for container types
 *       (collections, maps, arrays) and for the holder interfaces
 *       ({@link IFieldDataHolder}, {@link IDataSerializable}, Forge's
 *       {@code INBTSerializable}) with priority-based predicate matching.
 *       More specific types (e.g., {@code IntCollection}) get higher priority than
 *       general ones (e.g., {@code Collection})</li>
 *   <li><strong>Hash strategies</strong> — registers {@link ItemStack} and
 *       {@link FluidStack} hash/equality strategies for change detection, plus the
 *       {@code ItemStack[]}/{@code FluidStack[]} array counterparts</li>
 *   <li><strong>Enum registration</strong> — marks {@link LogicalSide} and
 *       {@link Direction} as "fixed" enums for ordinal-based persistence</li>
 *   <li><strong>Test blocks</strong> — in development mode only, registers the
 *       {@code test} package blocks/entities/items for manual testing</li>
 * </ol>
 *
 * <p>The type registrations — the field factories, the access factories, the hash strategies and
 * the fixed enums — live in {@link #init()}, which the constructor calls after the channels are
 * up. They are static tables, so a development harness (a benchmark, a plain test) can call
 * {@link #init()} on its own and get the same field metadata a running game has; the channels
 * and the test blocks stay the constructor's business.</p>
 *
 * <h3>Factory priority system:</h3>
 * <p>When resolving a factory for an unknown field type, factories are checked in
 * descending priority order. Higher-priority predicates match first. For example,
 * {@code IntCollection} (priority 1000) matches before {@code Collection} (priority 100),
 * ensuring the more specific handler is used.</p>
 *
 * <h3>Extending with custom types:</h3>
 * <p>Downstream mods can register additional factories, access factories, codecs,
 * strategies, and their own field annotations by calling the static registration methods in
 * {@link FieldDefinitionStorage} ({@link FieldDefinitionStorage#registerAnnotation(Class)} makes
 * the library record the fields a custom annotation marks) and {@link DataSyncCodec} during
 * their own mod initialization.</p>
 *
 * <p><strong>Register before first use:</strong> the registration methods synchronize on
 * their backing table, but lookups are lock-free and the resolved factory/codec is cached
 * per type, so a later registration can be shadowed by an already-cached entry. Populate
 * your registrations during mod construction, before any holder of the affected type is
 * scanned (concurrent registration from another thread is not supported).</p>
 *
 * @see FieldDefinitionStorage
 * @see DataSyncCodec
 * @see DataSyncNetwork
 * @see com.gto.datasynclib.remote.RemoteInvoker
 */
@Mod(DataSyncLib.MOD_ID)
public final class DataSyncLib {

    public static final String MOD_ID = "datasynclib";

    public static final Logger LOGGER = LoggerFactory.getLogger("Data Sync Lib");


    /**
     * Whether {@link #init()} has populated the tables — see there.
     */
    private static volatile boolean initialized;

    public DataSyncLib(FMLJavaModLoadingContext context) {
        DataSyncEvent.init();
        DataSyncCodec.init();
        DataSyncNetwork.init();
        init();
        if (FMLLoader.isProduction()) return;
        // Register test blocks and block entities (development mode only)
        var modEventBus = context.getModEventBus();
        com.gto.datasynclib.test.lab.LabContent.register(modEventBus);
        if (FMLLoader.getDist().isClient()) {
            com.gto.datasynclib.test.lab.LabMenuClient.register(modEventBus);
            com.gto.datasynclib.test.lab.entity.LabEntityClient.register(modEventBus);
        }
        ModBlocks.BLOCKS.register(modEventBus);
        ModBlockEntities.BLOCK_ENTITIES.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModEntityTypes.ENTITY_TYPES.register(modEventBus);
    }

    /**
     * Registers the library's built-in field types — the factories, the hash strategies, the fixed
     * enums and the value converters — with {@link FieldDefinitionStorage} and {@link DataSyncCodec}.
     *
     * <p>The mod constructor calls this before anything can be scanned, and the tables it fills are
     * static, so a development harness (a benchmark, a plain test) that runs outside a Forge launch
     * can call it too instead of duplicating the registration list. It is idempotent: a second call
     * (the constructor's, when a consumer already initialized the tables) returns immediately, and
     * every individual registration is a table put, so nothing is registered twice.</p>
     *
     * <p>It does <strong>not</strong> touch the network channels or the event bus — those are the
     * mod constructor's own job — so it can run without a {@code FMLJavaModLoadingContext}.</p>
     */
    public static void init() {
        if (initialized) return;
        synchronized (DataSyncLib.class) {
            if (initialized) return;
            // the primitive aliases of the wrapper codecs: a scan or a remote method that names
            // `int`/`double` resolves through them (the codecs themselves register in the class
            // initializer of DataSyncCodec)
            DataSyncCodec.init();
            // Built-in registration below: all of it must happen here, in mod construction, because
            // FieldDefinitionStorage caches the resolved factory per field type on first scan — a
            // registration that arrives later is ignored. Downstream mods extend the same tables
            // from their own constructor (see FieldDefinitionStorage's registration methods).
            // The library's own extension annotation: @SaveToItem fields travel with the block item.
            // Its attributes are parsed once per field by the annotation's metadata factory, the same
            // entry point a downstream annotation uses.
            registerAnnotation(SaveToItem.class, SaveToItemMetadata::create);
            // Primitive field factories (exact-type match)
            registerLocal(boolean.class, BooleanField::new);
            registerLocal(byte.class, ByteField::new);
            registerLocal(char.class, CharField::new);
            registerLocal(double.class, DoubleField::new);
            registerLocal(float.class, FloatField::new);
            registerLocal(int.class, IntField::new);
            registerLocal(long.class, LongField::new);
            registerLocal(short.class, ShortField::new);
            // Object field factory: matches any type with a registered DataSyncCodec
            registerCustomFactory(DataSyncCodec::contains, k -> ObjCodecField::new, 100);

            // Generic object field factory: matches parameterized types with registered generic codecs
            registerCustomGenericFactory(DataSyncCodec::contains, (t, gt) -> {
                var codec = DataSyncCodec.get(t, gt);
                if (codec == null) throw new IllegalArgumentException("No codec for " + t + " " + Arrays.toString(gt));
                return d -> new CustomObjCodecField<>(d, codec);
            }, 100);

            // Access-mode factories for primitive arrays
            registerAccessFactory(boolean[].class, BooleanArrayAccess::new);
            registerAccessFactory(byte[].class, ByteArrayAccess::new);
            registerAccessFactory(int[].class, IntArrayAccess::new);
            registerAccessFactory(long[].class, LongArrayAccess::new);
            registerAccessFactory(double[].class, DoubleArrayAccess::new);
            registerAccessFactory(float[].class, FloatArrayAccess::new);
            registerAccessFactory(short[].class, ShortArrayAccess::new);
            registerAccessFactory(char[].class, CharArrayAccess::new);

            // Access-mode factories: IFieldDataHolder/IDataSerializable (highest priority for containers)
            registerAccessInterfaceFactory(IFieldDataHolder.class, k -> FieldDataHolderAccess::new, 2000);
            registerAccessInterfaceFactory(IDataSerializable.class, k -> SerializableAccess::new, 5000);
            // Forge's INBTSerializable (ItemStackHandler, FluidTank, custom INBTSerializable POJOs).
            // Priority sits below the two library interfaces above (so an explicit IFieldDataHolder/
            // IDataSerializable still wins) and above plain Collection/Map.
            // Note: change detection compares serializeNBT() deeply on every check, so on hot fields
            // prefer @SyncToClient(autoDetect = false) + markFieldsForSync.
            registerAccessInterfaceFactory(INBTSerializable.class, k -> TagSerializableAccess::new, 1000);

            // Access-mode factories: FastUtil primitive collections → general Collection (descending specificity)
            registerAccessInterfaceFactory(IntCollection.class, k -> IntCollectionAccess::new, 1000);
            registerAccessInterfaceFactory(LongCollection.class, k -> LongCollectionAccess::new, 1000);
            registerAccessInterfaceFactory(Collection.class, k -> CollectionAccess::new, 100);

            // Access-mode factories: FastUtil primitive maps → general Map (descending specificity)
            registerAccessInterfaceFactory(Reference2LongMap.class, k -> Reference2LongMapAccess::new, 1000);
            registerAccessInterfaceFactory(Object2LongMap.class, k -> Object2LongMapAccess::new, 1000);
            registerAccessInterfaceFactory(Reference2IntMap.class, k -> Reference2IntMapAccess::new, 1000);
            registerAccessInterfaceFactory(Object2IntMap.class, k -> Object2IntMapAccess::new, 1000);
            registerAccessInterfaceFactory(Map.class, k -> MapAccess::new, 100);

            // Access-mode factories: non-primitive arrays (custom predicates with codec lookup)
            registerAccessCustomFactory(c -> c.isArray() && !c.componentType().isPrimitive() && IFieldDataHolder.class.isAssignableFrom(c.componentType()), c -> FieldDataHolderArrayAccess::new, 2000);
            registerAccessCustomFactory(c -> c.isArray() && !c.componentType().isPrimitive() && IDataSerializable.class.isAssignableFrom(c.componentType()), c -> SerializableArrayAccess::new, 5000);
            // Forge INBTSerializable components (ItemStackHandler[], FluidTank[], ...). Priority mirrors
            // the scalar registration: below the two library interfaces, above the generic codec-backed
            // array factory below, which would otherwise ask for a codec of the component type.
            registerAccessCustomFactory(c -> c.isArray() && !c.componentType().isPrimitive() && INBTSerializable.class.isAssignableFrom(c.componentType()), c -> TagSerializableArrayAccess::new, 1000);

            registerAccessCustomFactory(c -> c.isArray() && !c.componentType().isPrimitive(), c -> {
                var codec = DataSyncCodec.get(c.componentType());
                if (codec == null) throw new IllegalArgumentException("No codec for " + c);
                return d -> new ArrayAccess<>(d, codec);
            }, 200);

            // Hash strategies for mutable Minecraft types in change detection
            // (ItemStackHashStrategy/FluidStackHashStrategy also offer ITEM/ITEM_AND_TAG and
            // FLUID/FLUID_AND_TAG levels, selectable per field with @Strategy)
            registerStrategy(ItemStack.class, ItemStackHashStrategy.ALL);
            registerStrategy(FluidStack.class, FluidStackHashStrategy.ALL);
            // Array counterparts. A strategy is looked up by the field's *exact* type, so an array field
            // needs its own registration. ItemStack has no content-based hashCode/equals, so without this
            // an ItemStack[] field would only notice a replaced slot, not a stack edited in place;
            // FluidStack does have them, so FluidStack[] already works unregistered — the registration
            // there is for the level selection (ignore amount/NBT) and for symmetry with the scalar field.
            registerStrategy(ItemStack[].class, ItemStackArrayHashStrategy.ALL);
            registerStrategy(FluidStack[].class, FluidStackArrayHashStrategy.ALL);

            // "Fixed" enums use ordinal-based persistence (compact, but order-sensitive)
            EnumUtil.addFixedEnum(LogicalSide.class);
            EnumUtil.addFixedEnum(Direction.class);
            EnumUtil.addFixedEnum(Direction.Axis.class);
            NbtUtil.init(); // no-op hook, kept for initialization ordering
            JavaValueOps.init(); // the converters a value the type set does not cover is stored through

            initialized = true;
        }
    }
}
