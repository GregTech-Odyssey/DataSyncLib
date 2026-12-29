package com.gto.datasynclib.test.lab.entity;

import com.gto.datasynclib.test.ModEntityTypes;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.IEventBus;

public final class LabEntityClient {
    private LabEntityClient() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(LabEntityClient::registerRenderers);
    }

    private static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntityTypes.TEST_ENTITY.get(), Renderer::new);
        event.registerEntityRenderer(ModEntityTypes.LAB_COUNTER.get(), Renderer::new);
        event.registerEntityRenderer(ModEntityTypes.LAB_ROTOR.get(), Renderer::new);
    }

    private static final class Renderer<T extends Entity> extends EntityRenderer<T> {
        private final BlockRenderDispatcher blocks;

        Renderer(EntityRendererProvider.Context context) {
            super(context);
            blocks = context.getBlockRenderDispatcher();
        }

        @Override
        public ResourceLocation getTextureLocation(T entity) {
            return InventoryMenu.BLOCK_ATLAS;
        }

        @Override
        public void render(T entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
            pose.pushPose();
            pose.translate(0, entity.getBbHeight() / 2, 0);
            Block block;
            Component label;
            if (entity instanceof LabCounter counter) {
                block = (counter.count() & 1) == 0 ? Blocks.EMERALD_BLOCK : Blocks.GOLD_BLOCK;
                label = Component.literal("Count: " + counter.count());
            } else if (entity instanceof LabRotor rotor) {
                block = rotor.reversed() ? Blocks.REDSTONE_BLOCK : Blocks.DIAMOND_BLOCK;
                float angle = (entity.level().getGameTime() % 120 + partialTick) * 3 * rotor.speed();
                pose.mulPose(Axis.YP.rotationDegrees(angle));
                label = Component.literal((rotor.reversed() ? "Reverse" : "Forward") + " x" + Math.abs(rotor.speed()));
            } else {
                block = Blocks.AMETHYST_BLOCK;
                label = Component.literal("TestEntity");
            }
            float width = entity.getBbWidth() * 0.7F;
            pose.scale(width, entity.getBbHeight() * 0.8F, width);
            pose.translate(-0.5, -0.5, -0.5);
            blocks.renderSingleBlock(block.defaultBlockState(), pose, buffers, light, OverlayTexture.NO_OVERLAY);
            pose.popPose();
            renderNameTag(entity, label, pose, buffers, light);
        }
    }
}
