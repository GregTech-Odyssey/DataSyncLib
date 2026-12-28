package com.gto.datasynclib.test.lab;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.test.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;

import static net.minecraft.commands.Commands.literal;

final class LabCommands {
    static void register() {
        MinecraftForge.EVENT_BUS.addListener(LabCommands::commands);
    }

    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(literal("dslab").requires(s -> s.hasPermission(2))
                .executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal("/dslab kit 获取测试台 · /dslab entities 生成实体 · /dslab test 运行自测"), false);
                    return 1;
                })
                .then(literal("kit").executes(ctx -> {
                    var player = ctx.getSource().getPlayerOrException();
                    for (var station : LabContent.STATIONS) {
                        var stack = new ItemStack(station.item.get());
                        if (!player.addItem(stack)) player.drop(stack, false);
                    }
                    player.sendSystemMessage(Component.literal("已发放三个测试台。放置后右键打开，空手潜行右键快速修改。"));
                    return 3;
                }))
                .then(literal("entities").executes(ctx -> {
                    var source = ctx.getSource();
                    var player = source.getPlayerOrException();
                    var center = player.blockPosition().relative(player.getDirection(), 3);
                    int count = 0;
                    for (var type : java.util.List.<net.minecraft.world.entity.EntityType<?>>of(ModEntityTypes.LAB_COUNTER.get(), ModEntityTypes.LAB_ROTOR.get())) {
                        var pos = center.relative(player.getDirection().getClockWise(), type == ModEntityTypes.LAB_COUNTER.get() ? -1 : 1);
                        var entity = type.create(source.getLevel());
                        if (entity == null) continue;
                        entity.moveTo(pos.getX() + .5, pos.getY(), pos.getZ() + .5, 0, 0);
                        if (source.getLevel().noCollision(entity) && source.getLevel().addFreshEntity(entity)) count++;
                    }
                    if (count < 2) source.sendFailure(Component.literal("部分实体未能生成，请检查前方三格的空间。"));
                    if (count > 0) player.sendSystemMessage(Component.literal("右键计数或调速，潜行右键清零或反转。"));
                    return count;
                }))
                .then(literal("test").executes(ctx -> runSuites(ctx.getSource()))));
    }

    private static int runSuites(CommandSourceStack source) {
        int failed = 0;
        for (var suite : Suite.values()) {
            try {
                suite.run.run();
                source.sendSuccess(() -> Component.literal("§a✓ " + suite), false);
            } catch (RuntimeException | AssertionError error) {
                failed++;
                DataSyncLib.LOGGER.error("Lab suite {} failed", suite, error);
                source.sendFailure(Component.literal("✗ " + suite + "，详见日志"));
            }
        }
        return failed == 0 ? 1 : 0;
    }

    private enum Suite {
        CORE(DataSyncSelfTests::runAll), BLOCK(TestBlockEntityTests::runAll),
        JSON(JsonValueOpsTests::runAll), NBT(NbtValueOpsTests::runAll);
        final Runnable run;
        Suite(Runnable run) { this.run = run; }
    }
}
