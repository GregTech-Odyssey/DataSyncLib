package com.gto.datasynclib.test.lab;

import com.gto.datasynclib.LogicalSide;
import com.gto.datasynclib.test.ModEntityTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import net.minecraftforge.gametest.GameTestHolder;

@GameTestHolder("datasynclib")
@PrefixGameTestTemplate(false)
public final class LabGameTests {
    @GameTest(template = "lab")
    public static void stations(GameTestHelper test) {
        int mode = 0;
        for (var station : LabContent.STATIONS) {
            var pos = new BlockPos(1 + mode, 1, 1);
            test.setBlock(pos, station.block.get());
            var be = (LabBlockEntity) test.getBlockEntity(pos);
            test.assertTrue(be.mode() == mode && be.getType() == station.type.get(), "Wrong station type");
            be.act(1, 63);
            var restored = station.type.get().create(be.getBlockPos(), be.getBlockState());
            restored.load(be.saveWithoutMetadata());
            test.assertTrue(restored.value() == 1, "Disk value mismatch");
            if (mode == 1) test.assertTrue(restored.cells()[63] == 1, "Cell 63 lost");
            if (mode == 2) {
                var item = new CompoundTag();
                be.saveToItem(item, false);
                be.act(3, 0);
                be.loadFromItem(item);
                test.assertTrue(be.value() == 1, "Item restore mismatch");
            }
            mode++;
        }
        test.succeed();
    }

    @GameTest(template = "lab")
    public static void menu(GameTestHelper test) {
        var pos = new BlockPos(2, 1, 2);
        test.setBlock(pos, LabContent.MATRIX.block.get());
        var player = test.makeMockPlayer();
        var worldPos = test.absolutePos(pos);
        player.setPos(worldPos.getX(), worldPos.getY(), worldPos.getZ());
        var server = new LabMenu(22, player.getInventory(), worldPos);
        var client = new LabMenu(22, player.getInventory(), worldPos);
        player.containerMenu = server;
        test.assertTrue(client.applyMenuSync(LogicalSide.CLIENT, server.collectMenuSync(LogicalSide.SERVER)), "Open failed");
        client.submit(1, 42);
        var request = client.collectMenuSync(LogicalSide.CLIENT);
        server.applyMenuSync(LogicalSide.SERVER, request);
        server.applyMenuSync(LogicalSide.SERVER, request);
        test.assertTrue(server.accepted == 1 && server.cells[42] == 1, "Click missing or duplicated");
        client.applyMenuSync(LogicalSide.CLIENT, server.collectMenuSync(LogicalSide.SERVER));
        test.assertTrue(client.cells[42] == 1 && client.accepted == 1, "Missing acknowledgement");
        test.succeed();
    }

    @GameTest(template = "lab")
    public static void entitySpawnState(GameTestHelper test) {
        var source = ModEntityTypes.LAB_COUNTER.get().create(test.getLevel());
        var existing = ModEntityTypes.LAB_COUNTER.get().create(test.getLevel());
        var joining = ModEntityTypes.LAB_COUNTER.get().create(test.getLevel());
        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        var side = LogicalSide.SERVER;
        var ops = com.gto.datasynclib.datastream.codec.JavaValueOps.INSTANCE;
        try {
            test.assertTrue(source.getAddEntityPacket() != null, "Missing Forge spawn packet");
            source.writeSpawnData(buf);
            buf.writeInt(123456);
            existing.readSpawnData(buf);
            test.assertTrue(buf.readInt() == 123456, "Spawn frame consumed subclass bytes");
            source.getFieldDataManager().readFieldFromValue(7, ops, "count");
            source.getFieldDataManager().updateFieldDirtyFlags(side, true);
            source.writeSpawnData(buf);
            joining.readSpawnData(buf);
            test.assertTrue(joining.getFieldDataManager().writeFieldToValue("count", ops).equals(7), "Late observer missing state");
            source.getFieldDataManager().writeToNetworkBuffer(side, buf, false);
            test.assertTrue(buf.isReadable(), "Spawn snapshot consumed pending broadcast");
            existing.getFieldDataManager().readFromNetworkBuffer(LogicalSide.CLIENT, buf);
            test.assertTrue(existing.getFieldDataManager().writeFieldToValue("count", ops).equals(7), "Existing observer missed delta");
        } finally {
            buf.release();
        }
        test.succeed();
    }

    @GameTest(template = "lab")
    public static void entities(GameTestHelper test) {
        var player = test.makeMockPlayer();
        var counter = test.spawn(ModEntityTypes.LAB_COUNTER.get(), 1, 1, 1);
        var rotor = test.spawn(ModEntityTypes.LAB_ROTOR.get(), 3, 1, 1);
        counter.interact(player, InteractionHand.MAIN_HAND);
        rotor.interact(player, InteractionHand.MAIN_HAND);
        var ops = com.gto.datasynclib.datastream.codec.JavaValueOps.INSTANCE;
        test.assertTrue(counter.getFieldDataManager().writeFieldToValue("count", ops).equals(1), "Counter not advanced");
        test.assertTrue(rotor.getFieldDataManager().writeFieldToValue("speed", ops).equals(2), "Rotor not advanced");
        test.succeed();
    }
}
