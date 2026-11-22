# DataSyncLib

**Minecraft Data Synchronization Library** — Annotation-driven automatic data sync and persistence framework.

## Introduction

DataSyncLib is a data synchronization framework built for Minecraft mod development.
Using declarative annotations (`@SyncToClient`, `@SyncToServer`, `@SaveToDisk`), it automatically
handles client-server field synchronization, change detection, and disk persistence — drastically
reducing boilerplate code.

## Architecture

```
Annotations → FieldDefinitionStorage → DataFieldDefinition[]
                                         ↓
IFieldDataHolder → LazyFieldDataManager → FieldDataManager → DataField[]
                    (DCL lazy init)        (per-instance)     (AbstractField / AbstractFieldAccess)
```

- **FieldDefinitionStorage**: Scans class hierarchy for annotated fields, caches metadata globally
- **FieldDataManager**: Per-instance lifecycle manager — detects changes, serializes to network/disk
- **DataField hierarchy**: `AbstractField` (primitive values), `ObjField` (objects with codecs), `AbstractFieldAccess` (collections/maps/arrays)
- **DataSyncCodec**: Unified codec registry pairing `StreamCodec<B, T>` (network) with `ValueCodec` (persistence); the built-in buffer codecs live in `ByteBufCodecs`
- **Data type system**: 19-type sealed binary format, more compact than NBT, with VarInt encoding

## Key Features

- **🔁 Bidirectional Sync** — `@SyncToClient` and `@SyncToServer` handle server↔client field sync automatically. Async-safe.
- **💾 Auto Persistence** — `@SaveToDisk` fields are automatically written to/read from NBT data.
- **📡 Incremental Sync** — Built-in dirty flag mechanism transmits only changed fields via index-addressed protocol.
- **🔧 Extensible Codec** — Unified `DataSyncCodec` registry with 30+ pre-registered types, custom codec support via `@Codec`.
- **📢 Change Notification** — Per-field listener callbacks + `NotifiableHolder` system for reactive updates.
- **📦 DataComponent System** — Identity-keyed component data model via `DataComponentRegistry` + `DataComponentMap` with merge semantics.
- **🗂️ Registry Utility** — Generic registry with freeze/unfreeze lifecycle and built-in serialization (Stream/Data/Mojang Codec).
- **⚡ High Performance** — MethodHandle instead of reflection, FastUtil collections, multi-level caching, VarInt compact encoding.
- **🗜️ Data Type System** — Custom 19-type binary Data system, more compact than NBT Tag; a mod's own object extends it with a `ValueConverters` converter (`CustomTypes` is the library's own payload registry, not an extension point).
- **🧩 Ready to Use** — Extend `FieldDataHolderBlockEntity` to get full capabilities out of the box.
- **🪆 Nested Holders** — `@AdditionalHolder` recursively discovers fields in nested objects with composed getter chains; `childManager` mode gives a sub-object its own dedicated `FieldDataManager`.
- **🧬 Generic Hierarchy Resolution** — `ReflectUtil` resolves full generic arguments along superclasses/interfaces (e.g. `A<T> extends HashMap<String,T>` → `[String, T]`).
- **♻️ Registry Global Codec** — `Registry` auto-registers its stream + data codecs into the global `DataSyncCodec` when frozen with a known value type.
- **🎯 Custom Strategies** — `@Strategy` for custom hash/equality change detection on complex types (ItemStack, FluidStack, etc.).
- **🧷 Extension Annotations** — A mod registers its own field annotations; each class's scan collects them as `annotation type → (definition, annotation)` pairs.
- **🧳 Item-Carried State** — `@SaveToItem` fields travel with the block's dropped item and come back on placement.

## Quick Start

```java
public class MyBlockEntity extends FieldDataHolderBlockEntity {

    @SyncToClient
    @SaveToDisk
    private int energy = 0;

    @SyncToClient(scheduleUpdate = true)  // Triggers scheduleUpdate on client
    private String status = "idle";

    @SyncToServer(autoDetect = false)   // Only synced when explicitly marked
    private int clientConfig = 0;

    public MyBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.MY_BLOCK_ENTITY.get(), pos, state);
    }

    public void serverTick(ServerLevel level) {
        energy++;
        setChanged();  // Mark chunk for saving to disk
        DataSyncNetwork.syncBlockEntityToClient(this, false, true);  // Async-safe
    }

    // Called on client when a scheduleUpdate field changes
    @Override
    public void scheduleUpdate(LogicalSide side) {
        if (side.isClient()) {
            // Re-render or refresh UI
        }
    }
}
```

### Advanced: Nested Holders

```java
public class MachineBlockEntity extends FieldDataHolderBlockEntity {

    @AdditionalHolder  // Scans InventoryData for annotated fields
    private InventoryData inventory = new InventoryData();

    @AdditionalHolder
    private EnergyData energy = new EnergyData();

    // Child-manager mode: sub-object gets its own FieldDataManager, NOT flattened.
    @SaveToDisk
    @SyncToClient
    @AdditionalHolder(childManager = true)
    private ModuleData module = new ModuleData();
}

class InventoryData {
    @SaveToDisk @SyncToClient
    private int itemCount;
}

class EnergyData {
    @SaveToDisk @SyncToClient(skipWhen = "skipEmptyEnergy")
    private long storedEnergy;

    private boolean skipEmptyEnergy(long value) {
        return value <= 0;  // skip syncing while the tank is empty
    }
}

class ModuleData { // managed by its own child manager (no need to implement IFieldDataHolder)
    @SaveToDisk @SyncToClient
    private int ticks;
    @SaveToDisk
    private boolean enabled = true;
}
```

> **`@AdditionalHolder` modes:**
> - **Flat (default)** — recursively hoists the sub-object's annotated fields into the parent manager, resolved via composed getters.
> - **`childManager = true`** — the sub-object is NOT flattened; a dedicated `FieldDataManager` is generated for it (wrapped in `ChildFieldDataHolder`) and the whole object is treated as one field for network/disk. The sub-object need not implement `IFieldDataHolder`. Nested child managers are supported.


### Advanced: Custom Codec

```java
// 1. Define codec (FieldDataManager auto-discovers @SaveToDisk fields on the POJO)
private static final FieldDataCodec<MyConfig> CONFIG_CODEC =
    FieldDataManager.createCodec(MyConfig.class, MyConfig::new);

// 2. Reference on the field
@SaveToDisk
@SyncToClient
@Codec(saveCodec = "CONFIG_CODEC", syncCodec = "CONFIG_CODEC")
private MyConfig config = new MyConfig();

// Fields inside MyConfig annotated with @SaveToDisk automatically participate
class MyConfig {
    @SaveToDisk
    private int maxSpeed;
    @SaveToDisk
    private String mode;
}
```

### Advanced: Entity Sync

```java
public class MyEntity extends Entity implements IFieldDataHolder {

    private final LazyFieldDataManager fieldDataManager = new LazyFieldDataManager(this);

    @SyncToClient
    private int state = 0;

    @Override
    public FieldDataManager getFieldDataManager() {
        return fieldDataManager.get();
    }

    @Override
    public void tick() {
        if (!level().isClientSide()) {
            state = calculateState();
            DataSyncNetwork.syncEntityToClient(this);
        }
    }
}
```

> **Key points:**
> - `FieldDataHolderBlockEntity` already syncs on its own: it registers a background task on the
>   server (and client) executor and attempts a sync every `getMinSyncCycle()` periods, at most
>   `getMaxSyncCycle()` periods apart. Calling `DataSyncNetwork.syncBlockEntityToClient()` yourself
>   is still supported (async-safe) and is what a plain `IFieldDataHolder` needs.
> - `autoDetect = false` fields need `markFieldsForSync()` calls to trigger sync.
> - Persistence requires manual `setChanged()` calls on the BlockEntity.
> - `syncBlockEntityToClient(be, false, true)`: `false` = incremental (only changed), `true` = only fields with `autoDetect=true`.
> - See `TestBlockEntity` for a complete example with all features.

### Advanced: Registry Global Codec Auto-Registration

`Registry` is a generic registry that assigns stable integer IDs (for the compact network `streamCodec`) and encodes by key (for the self-describing disk `valueCodec`). When you supply the **value's runtime type**, `freeze()` automatically registers both codecs into the global `DataSyncCodec`.

```java
Registry<String, ResearchTag> TAGS = new Registry<>(
        "gtocore:research_tag", ValueCodec.STRING,  // key codec (encode/decode by key)
        t -> t.name,                                     // keyGetter: derive key from value
        ResearchTag.class);                              // value runtime type (for global registration)
TAGS.unfreeze();
TAGS.register("material", MATERIAL);
TAGS.freeze(); // ← auto: DataSyncCodec.get(ResearchTag.class) is now available
```

After freezing, any field of the registered value type can be serialized via the global `DataSyncCodec.get(...)` without manual registration.

### Advanced: SELF Converters for Custom Types

A type the built-in set does not cover reaches the carrier as a `SELF` value, which by default is
written with Java's serializer. Register a converter and it travels as an ordinary carrier value
instead — smaller, readable in a save file, and stable when the class changes:

```java
ValueConverters.Converter.<UUID>builder(ValueOps.Type.LONG_ARRAY, UUID.class)
        .write((ops, uuid) -> ops.createUUID(uuid))        // the payload, built through the ops
        .read((ops, data) -> ops.getUUID(data))
        .build();                                          // build() registers it
```

The `builder` id is the `ValueOps.Type` id of the payload the converter writes — not an id of the
converter's own, and nothing is written on the wire for it: a converted value is stored exactly as its
payload, so a UUID is a `LONG_ARRAY` whether a field codec wrote it or the value was opaque. Two
converters whose payloads are the same type share the id, and a class can only be registered once.

A converter that should stand for a whole family adds a predicate; predicates are consulted in
registration order, so register the narrow ones first — that is how one registration covers every
`IntList`, `IntSet` and so on:

```java
ValueConverters.Converter.<Tagged>builder(ValueOps.Type.STRING, Tagged.class)
        .when(Tagged.class::isAssignableFrom)              // every implementation
        .write((ops, tagged) -> ops.createString(tagged.tag()))
        .read((ops, data) -> Tagged.of(ops.getString(data)))
        .build();
```

`ValueOps#getSelf(data, Type.class)` is the read side: a value that already is that type comes back
as it is, a converted one is turned back by its converter, and anything else is reported instead of
guessed. `JavaValueOps#init()` registers the built-in set for you during mod construction:

- `UUID` as a `LONG_ARRAY`, `BigInteger` and `BigDecimal` as a `BYTE_ARRAY`, and the arrays the type set
  has no id of its own for — `boolean[]` as a `BYTE_ARRAY`, `short[]`/`char[]`/`float[]` as an
  `INT_ARRAY`, `double[]` as a `LONG_ARRAY` — each the payload the matching `ValueOps#createXxx` produces.
- **FastUtil's primitive collections** — `IntList`/`LongList` as the primitive array (the shape their field
  codecs already write, so a value is not a list of boxed numbers) and `IntSet`/`LongSet` as the same
  arrays. A *sorted* set keeps Java serialization on purpose: the payload holds no order, so rebuilding one
  would hand back a set that answers differently than it was stored.
- An enum is a field type the library handles (`DataSyncCodec` stores it by ordinal or by name); as a bare
  *value* it has no converter, so store enums in fields or in a collection whose element type they are.

> **`CustomTypes` is the library's registry, not yours.** Its ids are raw `int`s in one global table that
> both a save file and the network carry: the ids below 16 are already taken (NBT `0…2`, JSON `3…5`), nothing
> reserves a range for anyone else, a collision is fatal rather than a merge, and an id that has shipped can
> never be handed back. A payload format is also something every peer has to agree on — a client without the
> type refuses the value rather than degrading — so a format registered there leaks into the wire format of
> the whole game. A mod's own object is a **value**, and `ValueConverters` above is where a value goes: no id,
> no new format, nothing to collide with. Reading a custom value (`ops.isCustom`, `ops.getCustom`) stays open
> to everyone, since those are the library's own payloads coming back.

### Advanced: Files and Their Version

`FileUtil` reads and writes a payload through the half it needs — a `StreamDecoder`/`StreamEncoder`
(network codecs), a `ValueDecoder`/`ValueEncoder` (carrier codecs) — and never copies the payload on its
way to or from the file. A payload whose reading depends on the version it was written at puts that
version **in the file itself**:

```java
FileUtil.writeVersioned(path, DATA_VERSION, codec, value);   // VarInt version at the head, then the payload
var value = FileUtil.readVersioned(path, codec);             // the version comes back with the payload
```

* The writer takes an explicit `int` version; the reader does not, because it reads the version off the
  head of the file.
* A stream codec sees a `VersionedFriendlyByteBuf` (a `FriendlyByteBuf` that also carries the version) and
* `ValueCodec.versioned(version, current, previous)` and `DiskByteBufCodecs.versioned(...)` do that branching
  for you: a payload older than `version` reads with `previous`, everything else with `current`, and
  writing is always `current`. `DataSyncCodec.versioned(...)` pairs both halves, and the instance forms
  read `CURRENT.versioned(version, OLD)`.
  asks `buf.version()`; a carrier codec gets it in its `ValueOps`, from `ops.dataVersion()`.
* The version is written as a VarInt and must be in `1 .. FileUtil.MAX_VERSION`. Version `0` is not a
  version this library writes, so a file that predates versioning — whose payload begins where the version
  would — is refused, which is what makes a plain fallback work:

```java
T value;
try {
    value = FileUtil.readVersioned(path, codec);
} catch (RuntimeException e) {
    value = FileUtil.read(path, legacyCodec);   // written before the file carried a version
}
```

That is the intended way to migrate an existing file format: write versioned from now on, keep the old
reader behind the catch, and delete the old codec once no file that needs it is left. Files whose bytes
are not this library's own — shipped resources, human-readable exports, disposable caches — stay
unversioned.

### Advanced: Generic Hierarchy Resolution

`ReflectUtil` provides utilities to resolve full generic arguments along a field type's **superclass / interface / multi-level** hierarchy — useful when a generic ancestor fixes some parameters.

```java
// class A<T> extends HashMap<String, T>
// field: A<Integer> value;
Type fieldType = A.class.getDeclaredField("value").getGenericType(); // A<Integer>
Class<?>[] args = ReflectUtil.getResolvedGenericArguments(fieldType, HashMap.class);
// → [String.class, Integer.class]  (HashMap's 2 args: String fixed + T→Integer substituted)
```

Supports generic superclasses, generic interfaces (`List<T>`), multi-level inheritance, and bounded wildcards.

### Advanced: Extension Annotations

A mod can hand its own field annotations to the library. Once registered, an annotation becomes a
reason for a field to be managed (exactly like `@AddToManager`), and scanning a class records every
field carrying it — the annotation instance paired with that field's `DataFieldDefinition` — under
the annotation type in the class's storage. An optional metadata factory can be passed at
registration to store the parsed form of the annotation's attributes with each record.

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface DirtyTracked {
    String channel() default "default";
}

// in mod construction, next to the factory registrations
FieldDefinitionStorage.registerAnnotation(DirtyTracked.class,
        (lookup, definition, type, annotation) -> annotation.channel());   // optional user metadata

public class MyBlockEntity extends FieldDataHolderBlockEntity {

    @SaveToDisk
    @DirtyTracked(channel = "energy")
    private int energy;

    @DirtyTracked(channel = "status")   // managed by the custom annotation alone
    private int status;
}
```

Query them back:

```java
var storage = FieldDefinitionStorage.get(MyBlockEntity.class);
for (var annotated : storage.getAnnotatedFields(DirtyTracked.class)) {
    var channel = annotated.annotation().channel();   // the annotation instance
    var parsed = (String) annotated.metadata();       // built once by the factory during the scan
    var definition = annotated.definition();          // that field's definition: read/write through it
    definition.get(blockEntity);
}
```

* `FieldDefinitionStorage.AnnotatedField` is the `(definition, annotation, metadata)` triple. One
  annotation may mark several fields, and one field may carry several registered annotations.
* The metadata factory has the signature
  `(lookup, definition, managedType, annotation) -> Object`: `lookup` is a private-access `Lookup` for
  the declaring class (usable with `ReflectUtil.createAdaptedMethodHandle`), `definition` is the
  `DataFieldDefinition` built for the field (`definition.field` is the reflected field),
  `managedType` is the field's managed type (the `toManaged` type of a `@Conversion` field), and the
  returned object — anything — is computed once per annotated field and stored in `metadata()`.
  Without a factory, or when it returns `null`, `metadata()` is `null`.
* `getAnnotatedFields(...)` returns the array the class's storage holds — not a copy, read-only, and
  a lookup allocates nothing; a shared empty array is returned when no field matches.
* `getAnnotatedFieldDefinitions(...)` is that array reduced to the definitions, also built once with
  the storage: it is what an annotation consumer that only needs the fields should keep, so it never
  has to map the records on every write (the `@SaveToItem` payload does exactly that, and caches the
  `saveOnClone` subset per class as well).
* Registration validates the annotation: it must be `@Retention(RetentionPolicy.RUNTIME)` and
  `@Target(ElementType.FIELD)`, otherwise `IllegalArgumentException`. Registering the same annotation
  twice is a no-op.
* Register before the target class is first scanned (mod construction): a class's storage is cached
  for its lifetime, so a later registration is not retroactive.
* A field managed by the custom annotation alone takes part in the bulk
  `writeAllToValue`/`readAllFromValue` paths only — no automatic sync and no incremental save, exactly
  like `@AddToManager`.

### Advanced: State Carried by the Item (`@SaveToItem`)

A dropped block item carries no block data by default. Mark fields with `@SaveToItem` and they travel
with the item, coming back when it is placed — the shape GregTech Modern uses with its
`IDropSave`:

```java
public class MyMachineBlockEntity extends FieldDataHolderBlockEntity {

    @SaveToItem
    private int mode;          // written into the item on break, restored on place

    // the skip condition is the @SaveToDisk one; enabled = false keeps it out of the world save
    @SaveToItem(saveOnClone = false)
    @SaveToDisk(enabled = false, skipWhen = "isUpgradeInactive")
    private int upgradeMode;   // left out while inactive, and out of the clone item

    private boolean isUpgradeInactive(int mode) {
        return mode < 0;
    }

    @SaveToDisk
    private int energy;        // world save only, stays out of the item
}

// block side: the three hooks, all provided by the base class
public class MyMachineBlock extends FieldDataHolderBlock {
    public MyMachineBlock(Properties properties) { super(properties); }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new MyMachineBlockEntity(pos, state);
    }
}
```

* Only the marked fields reach the item. `@SaveToItem` manages its field on its own (like
  `@AddToManager`), so `@SaveToDisk` is not required; a field carrying both is written to both places.
* The payload lives in the item's **root tag** under `fields` (a byte array) and
  `fields_dataVersion` — the same carrier format a save file holds. The item stays a plain block
  item: nothing goes under `BlockEntityTag`.
* `saveOnClone = false` — only a real drop carries it; the creative pick-block clone starts without
  it. (The attribute cannot be named `clone`: an annotation element may not share a name with a
  method `Object` declares.)
* A skip condition is the `@SaveToDisk` one, because the item payload is written through the save
  path: `@SaveToDisk(enabled = false, skipWhen = "isUpgradeInactive")` on the field gates the item
  (and the default-value/`saveEmpty` rules too) without persisting anything. The same switch exists on
  `@SyncToClient`/`@SyncToServer` for a managed field that must stay out of one sync direction.
  ```java
  @SaveToItem
  @SaveToDisk(enabled = false, defaultValue = "0", listener = "onModeLoaded")
  private int mode;   // travels with the item, skips the default, never written to the save
  ```
* The block entity implements `IDropSave` (`FieldDataHolderBlockEntity` already does):
  `getDrops` → `saveToItem(tag, false)` on the block's own drop (the loot table result itself is not
  changed), `setPlacedBy` → `loadFromItem(tag)`, and `getCloneItemStack` →
  `saveToItem(tag, true)` so creative pick-block copies the state too.
* Extending `FieldDataHolderBlock` gives those three hooks for free; a block with its own base class
  calls the `IDropSave` static helpers instead — `IDropSave.getDrops(this, super.getDrops(state, params), params)`,
  `IDropSave.setPlacedBy(level, pos, stack)`, `IDropSave.getCloneItemStack(stack, level, pos)` — and the
  block entity side stays the same.
* The block base clears the tag when the block entity wrote nothing, so an ordinary drop keeps no
  empty NBT, and only the first matching drop is written to, so the state cannot be duplicated.

## Annotation Reference

| Annotation | Purpose | Key Attributes |
|------------|---------|---------------|
| `@SyncToClient` | Server→Client sync | `enabled` (default true), `autoDetect` (default true), `scheduleUpdate`, `skipWhen`, `listener` |
| `@SyncToServer` | Client→Server sync | `enabled` (default true), `autoDetect` (default true), `scheduleUpdate`, `skipWhen`, `listener` |
| `@SaveToDisk` | Disk persistence | `enabled` (default true), `key`, `skipWhen`, `saveEmpty`, `defaultValue`, `defaultValueGetter`, `listener` (disk-load callback) |
| `@Access` | Force access-mode (for containers) | `instanceAsValue` |
| `@AdditionalHolder` | Recursively scan nested object fields, or spawn a dedicated child manager | `childManager` (true = child-manager mode) |
| `@Codec` | Custom serialization | `saveCodec` / `syncCodec` / `writeToValue` / `readFromValue` etc. |
| `@Conversion` | Store/sync a field as another type via static `Function`s | `toManaged` (required), `toField` (optional) |
| `@Strategy` | Custom change detection strategy | `value` (static field name) |
| `@Generic` | Force generic-type factory resolution | — |
| `@AddToManager` | Add to manager without auto sync/persist | — |
| `@SaveToItem` | Field travels with the block's dropped item, restored on placement | `saveOnClone` |

Annotations a mod defines itself are registered with
`FieldDefinitionStorage.registerAnnotation(...)` and read back with `getAnnotatedFields(...)` — see
[Advanced: Extension Annotations](#advanced-extension-annotations).

## Data Flow

### Sync Flow (Server→Client)

```
Server tick()
  ├── Modify field values
  ├── DataSyncNetwork.syncBlockEntityToClient(be, false, true)
  │     ├── FieldDataManager.updateFieldDirtyFlags(SERVER, auto)
  │     │     └── Iterate syncToClientFields → detectChange()
  │     │           Compare current vs last snapshot → mark changed
  │     ├── FieldDataManager.writeToNetworkBuffer(SERVER, buf, writeAll)
  │     │     ├── writeCustomSyncData()            → custom data
  │     │     └── Iterate: writeVarInt(index) + value directly into the buffer
  │     ├── ByteBufUtil.writeToBytes(FriendlyByteBuf::new, …) → packet byte[]
  │     └── CHANNEL.send(TRACKING_CHUNK, packet)
  │
Client receive
  ├── handleBlockEntity()          (single handler; direction resolved from getOriginationSide())
        ├── applyBlockEntitySyncData(level, pos, data, CLIENT)
        │     └── ByteBufUtil.readFromBytes(FriendlyByteBuf::new, data, …)
        │     └── FieldDataManager.readFromNetworkBuffer(CLIENT, buf)
        │           ├── readCustomSyncData()
        │           ├── while buf: readVarInt(index) → field.readFromBuffer()
        │           └── scheduleUpdate=true → scheduleUpdate()
```

### Persistence Flow

```
BlockEntity.saveAdditional(tag)
  └── tag.putByteArray("field_save", JavaValueOps.INSTANCE.toBytes(writeToValue(JavaValueOps.INSTANCE)))
        └── FieldDataManager.writeToValue()
              ├── writeCustomSaveData()
              └── Iterate saveFields → field.writeToValue()
                    └── Produces carrier string map (key → value)

BlockEntity.load(tag)
  ├── Prefer "field_sync" (chunk-load sync data)
  └── Fallback "field_save" (disk persistence data)
        └── FieldDataManager.readFromValue(data, JavaValueOps.create(dataVersion()))
              ├── readCustomSaveData()
              └── Iterate saveFields → field.readFromValue()
```

## Documentation

### 📖 Full Documentation (open in browser)
The detailed documentation is provided as standalone HTML pages (open them directly in your browser,
not through the IDE's file viewer):

| Language | File | Content |
|----------|------|---------|
| 中文 | **[docs/index.html](docs/index.html)** | Architecture, data flow, API reference, annotation reference, usage guide |
| English | **[docs/index_en.html](docs/index_en.html)** | Architecture, data flow, API reference, usage guide |

> **How to open:** Right-click the file in your IDE and select "Open in Browser", or
> double-click the file in your file explorer. These are styled HTML pages with
> sidebar navigation — they are not designed to be viewed as raw source.

### 🌐 Translations
- **[README_zh.md](README_zh.md)** — 中文版 README（Chinese README with full examples and data flow diagrams）

## Dependencies

| Component | Version |
|-----------|---------|
| Minecraft | 1.20.1 |
| Forge | 47.4.21 |
| Java | 21 |
| FastUtil | (bundled with Forge) |
| Lombok | (compile-time only) |

## License

GNU LGPL 3.0
