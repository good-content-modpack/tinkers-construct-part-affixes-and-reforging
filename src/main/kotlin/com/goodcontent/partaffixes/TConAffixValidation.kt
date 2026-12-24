package com.goodcontent.partaffixes

import com.mojang.logging.LogUtils
import net.minecraft.resources.ResourceLocation
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.event.config.ModConfigEvent
import net.minecraftforge.registries.ForgeRegistries
import slimeknights.tconstruct.library.events.MaterialsLoadedEvent
import slimeknights.tconstruct.library.materials.MaterialRegistry
import slimeknights.tconstruct.library.materials.definition.IMaterial
import slimeknights.tconstruct.library.materials.definition.MaterialId
import slimeknights.tconstruct.library.modifiers.ModifierId
import slimeknights.tconstruct.library.modifiers.ModifierManager
import slimeknights.tconstruct.library.tools.part.ToolPartItem

object TConAffixValidation {
    private val logger = LogUtils.getLogger()

    @SubscribeEvent
    @Suppress("UNUSED_PARAMETER")
    fun onMaterialsLoaded(event: MaterialsLoadedEvent) = validateMaterials()

    @SubscribeEvent
    @Suppress("UNUSED_PARAMETER")
    fun onModifiersLoaded(event: ModifierManager.ModifiersLoadedEvent) = validateModifiers()

    fun onConfigLoading(event: ModConfigEvent.Loading) = validateAfterConfigChange(event)

    fun onConfigReloading(event: ModConfigEvent.Reloading) = validateAfterConfigChange(event)

    private fun validateAfterConfigChange(event: ModConfigEvent) {
        if (event.config.getSpec<net.minecraftforge.common.ForgeConfigSpec>() !== TConAffixConfig.SPEC) return
        if (MaterialRegistry.isFullyLoaded()) validateMaterials()
        if (ModifierManager.INSTANCE.isDynamicModifiersLoaded) validateModifiers()
    }

    private fun validateMaterials() {
        val registry = MaterialRegistry.getInstance()
        var errors = 0
        var unavailableOptionalEntries = 0
        val origins = listOf(AffixOrigin.GLOBAL, AffixOrigin.NETHER, AffixOrigin.AETHER)
        origins.forEach { origin ->
            for (tier in 1..4) {
                AffixOrigins.materialIds(origin, tier).forEach materialLoop@{ rawId ->
                    val id = MaterialId.tryParse(rawId)
                    if (id == null) {
                        logger.error("Tinkers Construct Affixes {} tier {} contains malformed material ID {}", origin.id, tier, rawId)
                        errors++
                        return@materialLoop
                    }
                    val material = registry.getMaterial(id)
                    val declaredTier = material.tier.coerceAtLeast(1)
                    when {
                        material == IMaterial.UNKNOWN -> {
                            logger.debug("Tinkers Construct Affixes {} tier {} optional material {} is not loaded; it will be excluded", origin.id, tier, id)
                            unavailableOptionalEntries++
                        }
                        material.isHidden -> {
                            logger.error("Tinkers Construct Affixes {} tier {} material {} is hidden", origin.id, tier, id)
                            errors++
                        }
                        declaredTier != tier -> {
                            logger.error("Tinkers Construct Affixes {} material {} declares tier {} but is configured in tier {}", origin.id, id, declaredTier, tier)
                            errors++
                        }
                    }
                }
            }
        }

        origins.forEach { origin ->
            val poolModes = if (origin == AffixOrigin.GLOBAL) listOf(false) else listOf(false, true)
            poolModes.forEach { exclusive ->
                val profiles = TConAffixRewards.allPartProfiles.filter { AffixOrigins.allowsPart(origin, it.itemId, exclusive) }
                var viableProfiles = 0
                profiles.forEach profileLoop@{ profile ->
                    val id = ResourceLocation.tryParse(profile.itemId)
                    val part = id?.let { ForgeRegistries.ITEMS.getValue(it) } as? ToolPartItem
                    if (part == null) {
                        if (id?.namespace == "tconstruct") {
                            logger.error(
                                "Tinkers Construct Affixes {} themed pool part {} is missing or is not a ToolPartItem",
                                origin.id, profile.itemId
                            )
                            errors++
                        } else {
                            logger.debug(
                                "Tinkers Construct Affixes {} optional pool part {} is unavailable; it will be excluded",
                                origin.id, profile.itemId
                            )
                            unavailableOptionalEntries++
                        }
                        return@profileLoop
                    }
                    val materialsByTier = TConAffixRewards.viableMaterialsByTier(part, origin)
                    val compatibleTiers = (1..4).filter { materialsByTier[it].orEmpty().isNotEmpty() }
                    if (compatibleTiers.isEmpty()) {
                        logger.error(
                            "Tinkers Construct Affixes {} {} pool part {} has no compatible loaded, visible material",
                            origin.id, poolName(exclusive), profile.itemId
                        )
                        errors++
                    } else if (!TConAffixRewards.hasPositiveWeightedMaterials(materialsByTier, origin)) {
                        logger.error(
                            "Tinkers Construct Affixes {} {} pool part {} has compatible tiers {} but all have zero weight",
                            origin.id, poolName(exclusive), profile.itemId, compatibleTiers.joinToString(",")
                        )
                        errors++
                    } else {
                        viableProfiles++
                    }
                }
                if (profiles.isNotEmpty() && viableProfiles == 0) {
                    if (exclusive) {
                        logger.debug("Tinkers Construct Affixes {} optional exclusive part pool is unavailable; rolls will use the themed fallback pool", origin.id)
                    } else {
                        logger.error("Tinkers Construct Affixes {} themed part pool has no viable reward profile", origin.id)
                        errors++
                    }
                }
            }
        }
        if (errors == 0) logger.info(
            "Tinkers Construct Affixes validated {} part profiles across {} physical origin pools; {} unavailable optional entries were excluded",
            TConAffixRewards.allPartProfiles.size, origins.size, unavailableOptionalEntries
        )
        else logger.error("Tinkers Construct Affixes material validation found {} error(s); invalid rewards will fail closed", errors)
    }

    private fun poolName(exclusive: Boolean): String = if (exclusive) "exclusive" else "themed"

    private fun validateModifiers() {
        val pool = TConAffixRewards.affixPool
        val stats = pool.flatMap { it.stats }.map { it.stat }.toSet()
        val invalidStats = stats.filter { numericAffixStat(it) == null }
        if (invalidStats.isNotEmpty()) logger.error("Tinkers Construct Affixes will ignore unknown or nonnumeric stat rolls: {}", invalidStats)
        val ids = pool.flatMap { it.modifiers }.map { it.id }.toSet()
        val invalid = ids.filter { id -> ModifierId.tryParse(id)?.let(ModifierManager.INSTANCE::contains) != true }
        val noPolicy = ids.filterNot(TConAffixRewards::hasGrantPolicy)
        if (invalid.isNotEmpty()) logger.error("Tinkers Construct Affixes will ignore unknown native modifier grants: {}", invalid)
        if (noPolicy.isNotEmpty()) logger.error("Tinkers Construct Affixes will ignore modifier grants without a tool policy: {}", noPolicy)
        if (invalidStats.isEmpty() && invalid.isEmpty() && noPolicy.isEmpty()) {
            logger.info("Tinkers Construct Affixes validated {} numeric stats and {} native modifier grants", stats.size, ids.size)
        }
    }
}
