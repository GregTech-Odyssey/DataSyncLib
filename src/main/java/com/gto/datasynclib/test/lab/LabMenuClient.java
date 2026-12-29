package com.gto.datasynclib.test.lab;

import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

public final class LabMenuClient {
    private LabMenuClient() {}

    public static void register(IEventBus bus) {
        bus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> {
            MenuScreens.register(LabMenu.TYPE.get(), LabScreen::new);
        }));
    }
}
