package com.goodcontent.partaffixes

import net.minecraft.resources.ResourceLocation
import net.minecraft.util.RandomSource
import net.minecraft.world.item.ItemStack
import net.minecraftforge.registries.ForgeRegistries
import slimeknights.tconstruct.library.materials.MaterialRegistry
import slimeknights.tconstruct.library.materials.definition.MaterialVariant
import slimeknights.tconstruct.library.materials.definition.MaterialVariantId
import slimeknights.tconstruct.library.tools.definition.module.material.ToolPartsHook
import slimeknights.tconstruct.library.tools.helper.ToolBuildHandler
import slimeknights.tconstruct.library.tools.item.IModifiable
import slimeknights.tconstruct.library.tools.nbt.MaterialNBT
import slimeknights.tconstruct.library.tools.nbt.ToolStack

/** Pack-owned loot assignments call these only on a successful roll, using the loot context RNG. */
object FieldLoot {
    private val heads = listOf("bone", "rock#stone", "flint")

    // One independent chance per global shape, not per material, affix or tool using it.
    internal fun rollPartIds(rate: Double, draw: () -> Float): List<String> =
        TConAffixRewards.partProfiles.mapNotNull { profile ->
            profile.itemId.takeIf { AffixOrigins.allowsPart(AffixOrigin.GLOBAL, it, false) && draw() < rate }
        }

    @JvmStatic fun addGeneralParts(random: RandomSource, rate: Double, loot: MutableList<ItemStack>) {
        for (id in rollPartIds(rate, random::nextFloat)) {
            val part = TConAffixRewards.rollAffixedPart(random, AffixOrigin.GLOBAL, "field_chest", setOf(id))
            if (part != null && !part.isEmpty) loot.add(part)
        }
    }

    @JvmStatic fun isOverworld(level: net.minecraft.world.level.Level): Boolean =
        level.dimension() == net.minecraft.world.level.Level.OVERWORLD

    /** Replace legacy chest injections only on the final, explicitly assigned Overworld roll. */
    @JvmStatic fun prepare(level: net.minecraft.world.level.Level, loot: MutableList<ItemStack>): Boolean {
        if (!isOverworld(level)) return false
        loot.removeIf { it.item == AffixItems.CACHE.get() || AffixItems.type(it) != null }
        return true
    }

    // The pack supplies the rolled tool ID, or all site tool IDs when no tool dropped.
    // Restrict the weighted draw before choosing a material; never bypass dimension gates.
    @JvmStatic fun part(random: RandomSource, tools: String): ItemStack {
        val allowed = if (random.nextInt(100) < 5) null else tools.split(',').flatMap { id ->
            val tool = ForgeRegistries.ITEMS.getValue(ResourceLocation(id)) as? IModifiable ?: return@flatMap emptyList()
            ToolPartsHook.parts(tool.toolDefinition).mapNotNull { ForgeRegistries.ITEMS.getKey(it.asItem())?.toString() }
        }.toSet()
        return TConAffixRewards.rollAffixedPart(random, AffixOrigin.GLOBAL, "overworld_chest", allowed) ?: ItemStack.EMPTY
    }

    @JvmStatic fun reagent(random: RandomSource): ItemStack = AffixItems.stack(GlobalAffixLoot.rollKillCurrency(random))

    @JvmStatic fun tool(random: RandomSource, id: String): ItemStack {
        if (!MaterialRegistry.isFullyLoaded()) return ItemStack.EMPTY
        val item = ForgeRegistries.ITEMS.getValue(ResourceLocation(id)) as? IModifiable ?: return ItemStack.EMPTY
        val parts = ToolPartsHook.parts(item.toolDefinition)
        if (parts.size !in 2..3) return ItemStack.EMPTY
        val materials = parts.map { part ->
            val name = when (ForgeRegistries.ITEMS.getKey(part.asItem())?.path) {
                "tool_handle", "tough_handle" -> "wood"
                "tool_binding" -> "string"
                "small_blade", "broad_blade", "pick_head", "small_axe_head", "adze_head", "large_plate",
                "slender_blade", "great_blade", "spear_head" -> heads[random.nextInt(heads.size)]
                else -> return ItemStack.EMPTY
            }
            val material = MaterialVariantId.parse("tconstruct:$name")
            if (!part.canUseMaterial(material.id)) return ItemStack.EMPTY
            MaterialVariant.of(material)
        }
        val stack = ToolBuildHandler.buildItemFromMaterials(item, MaterialNBT.of(*materials.toTypedArray()))
        val max = stack.maxDamage
        if (max < 10) return ItemStack.EMPTY
        val minDamage = (max + 9) / 10
        ToolStack.from(stack).damage = minDamage + random.nextInt(max / 5 - minDamage + 1)
        return stack
    }
}
