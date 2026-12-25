package com.goodcontent.partaffixes

import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.event.RegisterGameTestsEvent
import net.minecraftforge.fml.ModLoadingContext
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.config.ModConfig
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext

@Mod(TConAffixesMod.MOD_ID)
class TConAffixesMod {
    init {
        com.goodcontent.partaffixes.diagnostics.RuntimeDiagnostics.initialize()
        val modBus = FMLJavaModLoadingContext.get().modEventBus
        AffixItems.REGISTRY.register(modBus)
        FieldMaintenance.registry.register(modBus)
        AffixModifiers.REGISTRY.register(modBus)
        AffixLootModifiers.REGISTRY.register(modBus)
        AffixNetwork.register()
        modBus.addListener(TConAffixValidation::onConfigLoading)
        modBus.addListener(TConAffixValidation::onConfigReloading)
        modBus.addListener(::registerGameTests)
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, TConAffixConfig.SPEC)
        MinecraftForge.EVENT_BUS.register(TConAffixRewards)
        MinecraftForge.EVENT_BUS.register(GlobalAffixLoot)
        MinecraftForge.EVENT_BUS.register(TConAffixValidation)
    }

    private fun registerGameTests(event: RegisterGameTestsEvent) {
        event.register(TConAffixGameTests::class.java)
    }

    companion object {
        const val MOD_ID = "part_affixes"
    }
}
