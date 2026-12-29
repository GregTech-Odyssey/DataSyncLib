package com.gto.datasynclib.test.lab;

import com.gto.datasynclib.block.FieldDataHolderBlock;
import com.gto.datasynclib.test.ModBlockEntities;
import com.gto.datasynclib.test.ModBlocks;
import com.gto.datasynclib.test.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.registries.RegistryObject;

import java.util.List;

public final class LabContent {
    static final Station<LabBlockEntity.Counter> COUNTER = new Station<>("sync_counter", LabBlockEntity.Counter::new);
    static final Station<LabBlockEntity.Matrix> MATRIX = new Station<>("sync_matrix", LabBlockEntity.Matrix::new);
    static final Station<LabBlockEntity.Archive> ARCHIVE = new Station<>("sync_archive", LabBlockEntity.Archive::new);
    static final List<Station<?>> STATIONS = List.of(COUNTER, MATRIX, ARCHIVE);

    public static void register(IEventBus bus) {
        LabMenu.register(bus);
        bus.addListener(LabContent::creativeTab);
        LabCommands.register();
    }

    private static void creativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
            for (var station : STATIONS) event.accept(station.item.get());
        }
    }

    static final class Station<T extends LabBlockEntity> {
        final RegistryObject<Block> block;
        final RegistryObject<BlockEntityType<T>> type;
        final RegistryObject<Item> item;

        Station(String name, BlockEntityType.BlockEntitySupplier<T> factory) {
            block = ModBlocks.BLOCKS.register(name, () -> new LabBlock(this));
            type = ModBlockEntities.BLOCK_ENTITIES.register(name, () -> BlockEntityType.Builder.of(factory, block.get()).build(null));
            item = ModItems.ITEMS.register(name, () -> new BlockItem(block.get(), new Item.Properties().stacksTo(1)));
        }
    }

    private static final class LabBlock extends FieldDataHolderBlock {
        private final Station<?> station;
        LabBlock(Station<?> station) {
            super(Properties.of().strength(0.6f));
            this.station = station;
        }

        @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return station.type.get().create(pos, state);
        }

        @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
            if (level.isClientSide || type != station.type.get()) return null;
            return (world, pos, block, entity) -> {
                if (entity instanceof LabBlockEntity lab && lab.running() && world.getGameTime() % 10 == 0) {
                    lab.act(1, lab.value() & 63);
                }
            };
        }

        @Override public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
            if (!(level.getBlockEntity(pos) instanceof LabBlockEntity lab)) return InteractionResult.PASS;
            if (player instanceof ServerPlayer viewer) {
                if (player.isShiftKeyDown()) lab.act(1, lab.value() & 63);
                else NetworkHooks.openScreen(viewer, new SimpleMenuProvider(
                        (id, inventory, ignored) -> new LabMenu(id, inventory, pos), getName()), pos);
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
    }
}
