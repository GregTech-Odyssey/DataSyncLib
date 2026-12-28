package com.gto.datasynclib.test;

import com.gto.datasynclib.DataSyncLib;
import com.gto.datasynclib.test.lab.entity.LabCounter;
import com.gto.datasynclib.test.lab.entity.LabRotor;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Dev-only registration for the {@link TestEntity}.
 */
public final class ModEntityTypes {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, DataSyncLib.MOD_ID);

    public static final RegistryObject<EntityType<TestEntity>> TEST_ENTITY =
            ENTITY_TYPES.register("test_entity",
                    () -> EntityType.Builder.of(TestEntity::new, MobCategory.MISC)
                            .sized(0.6F, 1.8F)
                            .build("test_entity"));

    public static final RegistryObject<EntityType<LabCounter>> LAB_COUNTER =
            ENTITY_TYPES.register("lab_counter", () -> EntityType.Builder.of(LabCounter::new, MobCategory.MISC)
                    .sized(0.8F, 1.0F).build("lab_counter"));

    public static final RegistryObject<EntityType<LabRotor>> LAB_ROTOR =
            ENTITY_TYPES.register("lab_rotor", () -> EntityType.Builder.of(LabRotor::new, MobCategory.MISC)
                    .sized(1.0F, 1.0F).build("lab_rotor"));

    private ModEntityTypes() {
    }
}
