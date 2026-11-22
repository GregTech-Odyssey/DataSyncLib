package com.gto.datasynclib.test;

import com.gto.datasynclib.*;
import com.gto.datasynclib.annotations.*;
import com.gto.datasynclib.blockentity.FieldDataHolderBlockEntity;
import com.gto.datasynclib.blockentity.SaveToItem;
import com.gto.datasynclib.listener.ObjNotifiableHolder;
import com.gto.datasynclib.util.FieldDataCodec;
import com.gto.datasynclib.util.NbtUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import lombok.Getter;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemStackHandler;

import java.util.*;
import java.util.function.Function;

/**
 * Development-only block entity used as the subject of {@link TestBlockEntityTests}: it carries one
 * field per access/factory family so the suite can drive every managed code path through a real
 * {@code BlockEntity} (NBT save/load, network buffers, listeners, skip predicates, child managers, ...).
 *
 * <h3>How to read this class as an example</h3>
 * <p>Every field below is annotated the way an application would annotate it, and the comment above
 * it names the machinery that picks it up:</p>
 * <ul>
 *   <li>primitives and objects with a codec → value-mode fields ({@code IntField}, {@code ObjCodecField})</li>
 *   <li>{@code final} primitive arrays and containers → access-mode fields
 *       ({@code IntArrayAccess}, {@code CollectionAccess}, {@code MapAccess}, FastUtil variants)</li>
 *   <li>{@code IFieldDataHolder} / {@code INBTSerializable} members → holder accessors
 *       ({@code FieldDataHolderAccess}, {@code TagSerializableAccess}), arrays of them included</li>
 *   <li>{@code @AdditionalHolder(childManager = true)} → a plain POJO with its own manager</li>
 *   <li>{@code @Codec} / {@code @Conversion} → custom serialization and type adaptation</li>
 *   <li>{@code @SaveToDisk(listener)} / {@code @SyncToClient(listener)} → change-notification hooks</li>
 *   <li>{@code @RemoteCall} on a method, on a superclass method, or on a feature interface's
 *       {@code default} method → a remote-call target of the holder that answers it</li>
 * </ul>
 * <p>{@code TestBlockEntityTests} is the executable documentation for all of it — read the two side by
 * side. Fields and nested types are package-private on purpose so the suite can read and mutate them
 * directly. Only registered when the mod is not running in production (see {@code DataSyncLib}).</p>
 */
class TestBlockEntity extends FieldDataHolderBlockEntity {

    /**
     * The data version the test holder writes — deliberately not {@code 0}, so the save/load path
     * carries a real version through the tag and the codecs, instead of exercising only the default.
     */
    static final int DATA_VERSION = 7;

    static final FieldDataCodec<A> A_CODEC = FieldDataManager.createCodec(A.class, A::new);

    @Override
    protected int dataVersion() {
        return DATA_VERSION;
    }

    /**
     * Not annotated: must never show up in the managed definitions.
     */
    boolean isDirty;

    /**
     * Primitive value field ({@code IntField}): value-mode, persisted only.
     */
    @SaveToDisk
    int i;

    /**
     * {@code @SaveToItem}: the value travels with the dropped item instead of the world save —
     * {@code TestBlockEntityTests} drives the item round trip through
     * {@link FieldDataHolderBlockEntity#saveToItem(CompoundTag, boolean)} and
     * {@link FieldDataHolderBlockEntity#loadFromItem(CompoundTag)}, the hooks
     * {@link com.gto.datasynclib.block.FieldDataHolderBlock} calls from {@code getDrops} and
     * {@code setPlacedBy}. The field needs no {@code @SaveToDisk}: the annotation alone manages it.
     */
    @SaveToItem
    int itemOnly;

    /**
     * {@code @SaveToItem} attributes: the field is left out while {@link #skipItemSave(int)} says so,
     * and it is never written into a creative pick-block clone. {@code TestBlockEntityTests} checks
     * both filters.
     *
     * <p>The skip predicate lives on the switched-off {@code @SaveToDisk}: the item payload is written
     * through the same path a save uses, so its {@code skipWhen} applies to the item, and
     * {@code enabled = false} keeps the field out of the world save.</p>
     */
    @SaveToItem(saveOnClone = false)
    @SaveToDisk(enabled = false, skipWhen = "skipItemSave")
    int itemConditional;

    /**
     * Skip predicate referenced by {@code @SaveToDisk(skipWhen = "skipItemSave")}: the field is left
     * out of both the item and the (disabled) save while it is negative.
     */
    boolean skipItemSave(int value) {
        return value < 0;
    }

    /**
     * {@code @SaveToItem} with an {@code enabled = false} {@code @SaveToDisk}: the value travels with
     * the item, and the switched-off annotation still supplies its default-value filter and its load
     * listener, while the field never appears in the world save. {@code TestBlockEntityTests} checks
     * all three.
     */
    @SaveToItem
    @SaveToDisk(enabled = false, defaultValue = "3", listener = "onItemWithoutSaveLoaded")
    int itemWithoutSave;

    /**
     * Listener target of {@link #itemWithoutSave}: fires when the value comes back from the item,
     * never from a disk load.
     */
    int itemWithoutSaveLoaded = -1;

    void onItemWithoutSaveLoaded(int value) {
        itemWithoutSaveLoaded = value;
    }

    /**
     * Object array ({@code ArrayAccess} + the {@code String} codec); elements may be null.
     */
    @SaveToDisk
    final String[] uuids = new String[3];

    /**
     * Array of a type without content equality — see the array strategy registration for ItemStack[].
     */
    @SaveToDisk
    final ItemStack[] stacks = new ItemStack[9];

    /**
     * Scalar {@code ItemStack}: exercises the registered {@link com.gto.datasynclib.util.ItemStackHashStrategy}.
     */
    @SaveToDisk
    @SyncToClient
    ItemStack stack = new ItemStack(Items.IRON_INGOT, 1);

    /**
     * Scalar {@code FluidStack}: exercises the registered {@link com.gto.datasynclib.util.FluidStackHashStrategy}.
     */
    @SaveToDisk
    @SyncToClient
    FluidStack fluid = new FluidStack(Fluids.WATER, 1000);

    /**
     * Fluid array ({@code ArrayAccess} + the {@code FluidStack} codec), covered by the registered
     * {@link com.gto.datasynclib.util.FluidStackArrayHashStrategy} so an element refilled in place is
     * detected; a {@code null} slot means "no fluid" and is encoded as such.
     */
    @SaveToDisk
    final FluidStack[] tanks = new FluidStack[3];

    /**
     * Nested array: the element is itself an array, so it goes through {@code ArrayAccess} with an enum-array codec.
     */
    @SaveToDisk
    final Direction[][] directions = new Direction[3][3];

    /**
     * {@code java.util} containers → {@code CollectionAccess} / {@code MapAccess} (mutated in place).
     */
    @SaveToDisk
    final Set<String> uuidSet = new HashSet<>();

    @SaveToDisk
    final Map<Integer, Boolean> map = new HashMap<>();

    /**
     * Minecraft value type with a codec ({@code AABB}, hand-written pair).
     */
    @SaveToDisk
    AABB aabb = new AABB(1, 4, 5, 6, 1, 5);

    /**
     * {@code @Codec}: serialization delegated to the {@link FieldDataCodec} field named by the annotation.
     */
    @SaveToDisk
    @Codec(saveCodec = "A_CODEC", syncCodec = "A_CODEC")
    @SyncToClient
    A a = new A();

    /**
     * Nested {@code IFieldDataHolder}: kept as one field and synced through its own manager.
     */
    @SaveToDisk
    @SyncToClient
    final B b = new B(this);

    /**
     * Sync-only, container-typed field: the holder carries its own change detection and listener.
     */
    @SyncToServer
    final ObjNotifiableHolder<String> objectHolder = ObjNotifiableHolder.create(DataSyncCodec.STRING_CODEC);

    /**
     * {@code final} primitive arrays take the access-mode pair (snapshot + {@code Arrays.equals}).
     * A non-final one would be handled by the codec-backed value field instead.
     */
    @SaveToDisk
    @SyncToClient
    final int[] ints = new int[3];

    @SaveToDisk
    @SyncToClient
    final float[] floats = new float[4];

    /**
     * FastUtil containers → IntCollectionAccess / Object2IntMapAccess.
     */
    @SaveToDisk
    @SyncToClient
    final IntList intList = new IntArrayList();

    @SaveToDisk
    @SyncToClient
    final Object2IntMap<String> object2IntMap = new Object2IntOpenHashMap<>();

    /**
     * Forge {@code INBTSerializable} → TagSerializableAccess / TagSerializableArrayAccess.
     */
    @SaveToDisk
    @SyncToClient
    final ItemStackHandler handler = new ItemStackHandler(3);

    @SaveToDisk
    @SyncToClient
    final ItemStackHandler[] handlerArray = {new ItemStackHandler(2), new ItemStackHandler(2)};

    /**
     * {@code @AdditionalHolder(childManager = true)} → ChildManagerAccess over a plain POJO.
     */
    @SaveToDisk
    @SyncToClient
    @AdditionalHolder(childManager = true)
    ChildModule module = new ChildModule();

    /**
     * Hand-written codecs added to the built-in set.
     */
    @SaveToDisk
    @SyncToClient
    GlobalPos globalPos = GlobalPos.of(Level.OVERWORLD, new BlockPos(1, 2, 3));

    @SaveToDisk
    SectionPos sectionPos = SectionPos.of(1, 2, 3);

    @SaveToDisk
    Vec3i vec3i = new Vec3i(1, 2, 3);

    /**
     * Equals the configured default → skipped on disk; changing it makes it written.
     */
    @SaveToDisk(defaultValue = "7")
    int withDefault = 7;

    /**
     * Skipped while {@link #skipMe(int)} says so.
     */
    @SaveToDisk(skipWhen = "skipMe")
    int skipped = 0;

    /**
     * {@code autoDetect = false}: only sent after an explicit markFieldsForSync.
     */
    @SyncToClient(autoDetect = false)
    int manual = 0;

    /**
     * Target of the remote-call tests: {@code TestBlockEntityTests} invokes it through
     * {@link com.gto.datasynclib.remote.RemoteInvoker} (the receive path) exactly like the packet
     * handler does, and the manager-level {@code remoteCall} send path is exercised without a level.
     */
    int remoteMarked = 0;

    @RemoteCall
    public void remoteMark(int value) {
        this.remoteMarked = value;
        setChanged();
    }

    /**
     * Remote target covering the argument surface a call can carry.
     */
    int richInt = 0;
    String richText = null;
    int[] richArray = null;
    boolean richFlag = false;

    @RemoteCall("rich")
    public void rich(int value, String text, int[] array, boolean flag) {
        this.richInt = value;
        this.richText = text;
        this.richArray = array;
        this.richFlag = flag;
        setChanged();
    }

    /**
     * Instance-free remote target: a static method needs no target object on the receive side.
     */
    static int staticMarked = 0;

    @RemoteCall
    public static void staticMark(int value) {
        staticMarked = value;
    }

    /**
     * Client-only remote target: a call that arrives on the server side must be refused before the
     * method body runs, and vice versa for {@link #serverOnlyMark(int)}.
     */
    int clientOnlyMarked = 0;

    @RemoteCall(side = LogicalSide.CLIENT)
    public void clientOnlyMark(int value) {
        clientOnlyMarked = value;
    }

    int serverOnlyMarked = 0;

    @RemoteCall(side = LogicalSide.SERVER)
    public void serverOnlyMark(int value) {
        serverOnlyMarked = value;
    }

    /**
     * Exercises the {@code @SaveToDisk(listener = ...)} hook added in this version.
     */
    @SaveToDisk(listener = "onLoaded")
    int loaded = 0;

    int loadedListenerCalls = 0;
    int lastLoaded = -1;

    /**
     * Exercises the sync listener hook.
     */
    @SyncToClient(listener = "onSynced")
    int synced = 0;

    int syncedListenerCalls = 0;
    int lastSyncedOld = -1;

    /**
     * {@code @Conversion} example: the field is a {@code CompoundTag}, but the sync system
     * manages it as a {@code Map<String, Tag>} via this static Function. No toField is
     * needed because the field is {@code final} (the map is mutated in-place through the
     * {@code CompoundTag} API — {@code tagData.putInt(...)} etc.).
     */
    static final Function<CompoundTag, Map<String, Tag>> COMPOUND_TAG_MAP_FUNCTION = NbtUtil.COMPOUND_TAG_MAP;

    @SyncToClient
    @SaveToDisk
    @Conversion(toManaged = "COMPOUND_TAG_MAP_FUNCTION")
    final CompoundTag tagData = new CompoundTag();

    TestBlockEntity(BlockPos worldPosition, BlockState blockState) {
        super(ModBlockEntities.TEST_BLOCK_ENTITY.get(), worldPosition, blockState);
        objectHolder.value = "aaa";
        objectHolder.setReceiverListener((s, n, o) -> DataSyncLib.LOGGER.info("changed: {} {} {}", s, n, o));
        for (int i = 0; i < uuids.length; i++) {
            uuids[i] = UUID.randomUUID().toString().substring(24);
            uuidSet.add(UUID.randomUUID().toString().substring(24));
            map.put(i, Math.random() > 0.5);
            directions[i][i] = Direction.values()[i];
            stacks[i] = new ItemStack(Items.IRON_INGOT, i + 1);
            stacks[i].setDamageValue(i << 1);
        }
        tanks[0] = new FluidStack(Fluids.WATER, 1000);
        tanks[2] = new FluidStack(Fluids.LAVA, 500); // tanks[1] stays null on purpose: "no fluid here"
        intList.add(1);
        intList.add(2);
        object2IntMap.put("a", 1);
        handler.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, 1));
        handlerArray[0].setStackInSlot(0, new ItemStack(Items.GOLD_INGOT, 2));
        module.name = "module";
        module.values.add(1);
        tagData.putInt("aaa", 1);
    }

    /**
     * Skip predicate referenced by {@code @SaveToDisk(skipWhen = "skipMe")}.
     *
     * <p><b>Signature:</b> {@code (T fieldType) -> boolean}, non-static, declared on the same class as
     * the field (same rule for {@code @SyncToClient(skipWhen = ...)}/ {@code @SyncToServer(...)}). The
     * field is skipped when it returns {@code true}.</p>
     */
    boolean skipMe(int value) {
        return value < 0;
    }

    /**
     * Test hook: the BE-level save path ({@code saveAdditional} is protected in the base class).
     */
    CompoundTag saveToTag() {
        var tag = new CompoundTag();
        saveAdditional(tag);
        return tag;
    }

    /**
     * Test hook: the BE-level load path.
     */
    void loadFromTag(CompoundTag tag) {
        load(tag);
    }

    /**
     * Target of {@code @SaveToDisk(listener = "onLoaded")}.
     *
     * <p><b>Signature:</b> exactly one parameter of the field's declared type — {@code int} here, not
     * {@code Integer}. Called after a disk load only, and only when the field was present in the saved
     * data. It is the place to rebuild state derived from the restored value.</p>
     */
    void onLoaded(int value) {
        loadedListenerCalls++;
        lastLoaded = value;
    }

    /**
     * Target of {@code @SyncToClient(listener = "onSynced")}.
     *
     * <p><b>Signature:</b> {@code (T newValue, T oldValue)}. Called on the receiving side every time the
     * value is applied through the network path (not on disk loads), so it is the hook for reacting to a
     * peer's change.</p>
     */
    void onSynced(int newValue, int oldValue) {
        syncedListenerCalls++;
        lastSyncedOld = oldValue;
    }

    /**
     * The usual BlockEntity tick entry point: server and client halves are separated here so the example
     * shows both sync directions.
     */
    public static <T extends BlockEntity> void tick(Level level, BlockPos blockPos, BlockState blockState, T t) {
        if (level instanceof ServerLevel serverLevel && t instanceof TestBlockEntity testBlockEntity) {
            testBlockEntity.serverTick(serverLevel);
        } else if (level.isClientSide() && t instanceof TestBlockEntity testBlockEntity) {
            testBlockEntity.clientTick();
        }
    }

    /**
     * Runs the in-dev test suites exactly once per JVM.
     */
    static volatile boolean selfTestsRun = false;

    /**
     * Server-side tick: the pattern to copy is <em>change the fields, then ask the framework to sync</em>.
     *
     * <pre>{@code
     * DataSyncNetwork.syncBlockEntityToClient(this, all, autoDetectOnly);
     * //  all      = false -> incremental (only changed fields), true -> full state
     * //  autoDetectOnly = true  -> only fields with autoDetect = true are watched, false -> all of them
     * // The call is async-safe: the snapshot is taken now, the packet is sent on the server thread.
     * }</pre>
     *
     * <p>Persistence needs {@code setChanged()} (here driven by the {@link #isDirty} flag through
     * {@link #updateTick()}); fields declared with {@code autoDetect = false} additionally need
     * {@code getFieldDataManager().markFieldsForSync("name")} before the sync call.</p>
     */
    protected void serverTick(ServerLevel level) {
        updateTick();
        if (!selfTestsRun) {
            selfTestsRun = true;
            DataSyncSelfTests.runAll();
            TestBlockEntityTests.runAll();
            JsonValueOpsTests.runAll();
            NbtValueOpsTests.runAll();
        }
        if (level.getGameTime() % 20 == 0) {
            isDirty = true;
            ++b.a;
            b.c.value = b.a + "";
            a = new A(b.a);
            aabb = new AABB(1, 4, 5, 6, 1, b.a);
            tagData.putInt("aaa", tagData.getInt("aaa") + 1);
        }
    }

    /**
     * Client-side tick: the client→server direction, used here for the {@code @SyncToServer} field.
     * Because {@code objectHolder} is not marked with {@code autoDetect = false}, the explicit
     * {@code markFieldsForSync} call below is only there to demonstrate the manual-marking API.
     */
    protected void clientTick() {
        if (level.getGameTime() % 20 == 0) {
            getFieldDataManager().markFieldsForSync("objectHolder");
            DataSyncLib.LOGGER.info("tagData: {}", tagData);
            DataSyncLib.LOGGER.info("a.a: {}", a.a);
        }
    }

    public final void updateTick() {
        if (isDirty) {
            setChanged();
            isDirty = false;
        }
    }

    /**
     * POJO managed through {@code @Codec} + {@link FieldDataCodec}.
     */
    static class A {

        A(int a) {
            this.a = a;
        }

        A() {
        }

        @AddToManager
        int a;
    }

    /**
     * Nested {@link IFieldDataHolder}: handled by {@code FieldDataHolderAccess}.
     */
    static class B implements IFieldDataHolder, RemoteFeature {

        /**
         * The owner this holder sits in — what a remote call from here is addressed with; no modifier needed.
         */
        private final IFieldDataHolder owner;

        @SaveToDisk
        int a;

        @SaveToDisk
        Item b = Items.IRON_INGOT;

        @SyncToClient
        final ObjNotifiableHolder<String> c = ObjNotifiableHolder.create(DataSyncCodec.STRING_CODEC);

        int receiverCalls = 0;
        String lastReceived = null;

        B(IFieldDataHolder owner) {
            this.owner = owner;
            c.setReceiverListener((s, n, o) -> {
                DataSyncLib.LOGGER.info("D changed: {} {} {}", s, n, o);
                b = Items.COPPER_INGOT;
                receiverCalls++;
                lastReceived = n;
            });
        }

        @Override
        public IFieldDataHolder getParentHolder() {
            return owner;
        }

        @Getter
        final FieldDataManager fieldDataManager = new FieldDataManager(this);

        /**
         * Remote-call target on a <em>nested</em> holder: the payload is encoded via this holder's own
         * manager ({@code b.getFieldDataManager().writeRemoteCall("remoteMark", v)}) while the packet
         * addresses the block entity, so the receive side has to route the call down to here.
         */
        int remoteMarked = 0;

        @RemoteCall
        public void remoteMark(int value) {
            this.remoteMarked = value;
        }

        /**
         * The interface's annotated default, overridden here <em>without</em> {@code @RemoteCall}: the
         * call is allow-listed by the annotation on {@link RemoteFeature#featureMark(int)}, and must
         * still reach this override instead of the default body — which would have set
         * {@link #featureDefaultMarked} through {@link #acceptFeatureMark(int)}.
         */
        int featureOverridden = 0;

        int featureDefaultMarked = 0;

        @Override
        public void featureMark(int value) {
            featureOverridden = value;
        }

        @Override
        public void acceptFeatureMark(int value) {
            featureDefaultMarked = value;
        }

        /**
         * Third-level holder: a call made from here is addressed by the path
         * {@code [index of b, index of nested]}, so the receive side has to walk two fields.
         */
        final C nested = new C(this);
    }

    /**
     * Holder nested two levels deep, under {@link B}.
     */
    static class C implements IFieldDataHolder, RemoteFeature {

        /**
         * The owner this holder sits in — what a remote call from here is addressed with; no modifier needed.
         */
        private final IFieldDataHolder owner;

        @Getter
        final FieldDataManager fieldDataManager = new FieldDataManager(this);

        int marked = 0;

        C(IFieldDataHolder owner) {
            this.owner = owner;
        }

        @Override
        public IFieldDataHolder getParentHolder() {
            return owner;
        }

        @RemoteCall("cMark")
        public void cMark(int value) {
            this.marked = value;
        }

        /**
         * Set by the interface's {@code default} body, which this holder does not override — the other
         * half of the {@link RemoteFeature} case.
         */
        int featureMarked = 0;

        @Override
        public void acceptFeatureMark(int value) {
            featureMarked = value;
        }
    }

    /**
     * A feature interface with an annotated {@code default} method — the declaration a whole family of
     * holders shares, and the reason the remote scan walks interfaces: the method lives here, not on the
     * implementor, so scanning only the class chain would leave the call unreachable.
     *
     * <p>A {@code default} method cannot touch state itself, so it hands the value to the implementor's
     * {@link #acceptFeatureMark(int)}; an implementor that overrides {@link #featureMark(int)} gets the
     * call there instead — {@code B} does, {@code C} does not.</p>
     */
    interface RemoteFeature {

        /**
         * The implementor's half of {@link #featureMark(int)}.
         */
        void acceptFeatureMark(int value);

        @RemoteCall(side = LogicalSide.CLIENT)
        default void featureMark(int value) {
            acceptFeatureMark(value);
        }
    }

    /**
     * Interface inherited only through a superclass: {@link FeatureBase} implements it and
     * {@link FeatureDerived} only extends that, so the scan has to walk the interfaces of every class in
     * the chain, not just of the most derived one.
     */
    interface InheritedFeature {

        void acceptInheritedMark(int value);

        @RemoteCall
        default void inheritedMark(int value) {
            acceptInheritedMark(value);
        }
    }

    /**
     * Superclass carrying an annotated interface; the class that gets scanned is {@link FeatureDerived}.
     */
    static class FeatureBase implements InheritedFeature {

        int inheritedMarked = 0;

        @Override
        public void acceptInheritedMark(int value) {
            inheritedMarked = value;
        }
    }

    static class FeatureDerived extends FeatureBase {
    }

    /**
     * Plain POJO with its own child manager (does not implement {@link IFieldDataHolder}).
     */
    static class ChildModule {

        @SaveToDisk
        @SyncToClient
        int ticks;

        @SaveToDisk
        @SyncToClient
        String name = "";

        @SaveToDisk
        List<Integer> values = new ArrayList<>();
    }
}
