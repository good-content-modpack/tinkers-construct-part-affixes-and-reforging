package com.goodcontent.partaffixes

import net.minecraft.ChatFormatting
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.RandomSource
import net.minecraft.world.Container
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.tags.TagKey
import net.minecraftforge.event.entity.player.ItemTooltipEvent
import net.minecraftforge.event.entity.player.PlayerEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.ModList
import net.minecraftforge.registries.ForgeRegistries
import slimeknights.tconstruct.library.materials.MaterialRegistry
import slimeknights.tconstruct.library.materials.definition.IMaterial
import slimeknights.tconstruct.library.materials.definition.MaterialId
import slimeknights.tconstruct.library.modifiers.ModifierId
import slimeknights.tconstruct.library.modifiers.ModifierManager
import slimeknights.tconstruct.library.recipe.tinkerstation.ITinkerStationContainer
import slimeknights.tconstruct.library.tools.item.IModifiable
import slimeknights.tconstruct.library.tools.definition.module.material.ToolPartsHook
import slimeknights.tconstruct.library.tools.nbt.StatsNBT
import slimeknights.tconstruct.library.tools.nbt.ToolStack
import slimeknights.tconstruct.library.tools.part.IToolPart
import slimeknights.tconstruct.library.tools.part.ToolPartItem
import slimeknights.tconstruct.tables.block.entity.inventory.TinkerStationContainerWrapper
import kotlin.math.roundToInt

object TConAffixRewards {
    private const val TCON_MODID = "tconstruct"
    internal const val AFFIXES_TAG = "part_affixes_affixes"
    internal const val SOURCE_AFFIXES_TAG = "part_affixes_part_sources"
    internal const val SOURCE_SLOT = "source_slot"

    private const val MAX_PREFIXES = 3
    private const val MAX_SUFFIXES = 3
    private val uniqueModifierTier = Tier(0, "unique", 0.0, 0.0, 1)

    internal enum class PartFamily {
        MELEE_HEAD,
        TOOL_HEAD,
        HANDLE,
        BINDING,
        BOW,
        RANGED,
        ARMOR,
        SHIELD
    }

    internal enum class AffixKind(val id: String) {
        PREFIX("prefix"),
        SUFFIX("suffix"),
        IMPLICIT("implicit")
    }

    internal data class PartProfile(
        val itemId: String,
        val family: PartFamily,
        val weight: Int = 100
    )

    private data class PartCandidate(
        val profile: PartProfile,
        val item: ToolPartItem,
        val materialsByTier: Map<Int, List<IMaterial>>
    )

    internal data class Tier(
        val rank: Int,
        val name: String,
        val minPercent: Double,
        val maxPercent: Double,
        val weight: Int
    )

    internal data class StatLine(
        val stat: String,
        val scale: Double = 1.0
    )

    internal data class ModifierGrant(
        val id: String,
        val level: Int = 1
    )

    internal data class AffixDefinition(
        val id: String,
        val name: String,
        val kind: AffixKind,
        val group: String,
        val weight: Int,
        val families: Set<PartFamily>,
        val stats: List<StatLine>,
        val modifiers: List<ModifierGrant>,
        val tiers: List<Tier>
    ) {
        fun allows(family: PartFamily): Boolean = family in families
    }

    private val allFamilies = enumValues<PartFamily>().toSet()
    private val weaponFamilies = setOf(PartFamily.MELEE_HEAD, PartFamily.TOOL_HEAD, PartFamily.HANDLE, PartFamily.BINDING)
    private val headFamilies = setOf(PartFamily.MELEE_HEAD, PartFamily.TOOL_HEAD)
    private val weaponAndBowFamilies = weaponFamilies + PartFamily.BOW
    private val rangedFamilies = setOf(PartFamily.BOW, PartFamily.RANGED)
    private val armorFamilies = setOf(PartFamily.ARMOR, PartFamily.SHIELD)

    internal val partProfiles = listOf(
        PartProfile("tconstruct:pick_head", PartFamily.TOOL_HEAD, 120),
        PartProfile("tconstruct:small_blade", PartFamily.MELEE_HEAD, 120),
        PartProfile("tconstruct:hammer_head", PartFamily.TOOL_HEAD, 80),
        PartProfile("tconstruct:small_axe_head", PartFamily.TOOL_HEAD, 100),
        PartProfile("tconstruct:broad_axe_head", PartFamily.TOOL_HEAD, 70),
        PartProfile("tconstruct:broad_blade", PartFamily.MELEE_HEAD, 90),
        PartProfile("tconstruct:adze_head", PartFamily.TOOL_HEAD, 95),
        PartProfile("tconstruct:large_plate", PartFamily.ARMOR, 55),
        PartProfile("tconstruct:tool_binding", PartFamily.BINDING, 90),
        PartProfile("tconstruct:tough_binding", PartFamily.BINDING, 75),
        PartProfile("tconstruct:tool_handle", PartFamily.HANDLE, 120),
        PartProfile("tconstruct:tough_handle", PartFamily.HANDLE, 80),
        PartProfile("tconstruct:bow_limb", PartFamily.BOW, 85),
        PartProfile("tconstruct:bow_grip", PartFamily.BOW, 85),
        PartProfile("tconstruct:bowstring", PartFamily.BOW, 70),
        PartProfile("tconstruct:arrow_head", PartFamily.RANGED, 82),
        PartProfile("tconstruct:arrow_shaft", PartFamily.RANGED, 82),
        PartProfile("tconstruct:fletching", PartFamily.RANGED, 78),
        PartProfile("tconstruct:helmet_plating", PartFamily.ARMOR, 70),
        PartProfile("tconstruct:chestplate_plating", PartFamily.ARMOR, 70),
        PartProfile("tconstruct:leggings_plating", PartFamily.ARMOR, 70),
        PartProfile("tconstruct:boots_plating", PartFamily.ARMOR, 70),
        PartProfile("tconstruct:maille", PartFamily.ARMOR, 60),
        PartProfile("tconstruct:shield_core", PartFamily.SHIELD, 72)
    )

    internal val exclusivePartProfiles = listOf(
        PartProfile("tinkersweaponry:great_blade", PartFamily.MELEE_HEAD, 100),
        PartProfile("tinker_rapier:slender_blade", PartFamily.MELEE_HEAD, 100),
        PartProfile("additionalweaponry:defensive_handle", PartFamily.HANDLE, 100),
        PartProfile("tinkers_things:shield_plating", PartFamily.SHIELD, 100),
        PartProfile("tinkersweaponry:spear_head", PartFamily.MELEE_HEAD, 100)
    )

    internal val allPartProfiles: List<PartProfile> = partProfiles + exclusivePartProfiles

    private val commonTiers = listOf(
        Tier(1, "sovereign", 0.18, 0.24, 6),
        Tier(2, "exalted", 0.14, 0.18, 14),
        Tier(3, "potent", 0.10, 0.14, 32),
        Tier(4, "tempered", 0.06, 0.10, 58),
        Tier(5, "faint", 0.03, 0.06, 100)
    )

    private val defenseTiers = listOf(
        Tier(1, "sovereign", 0.16, 0.22, 6),
        Tier(2, "exalted", 0.12, 0.16, 14),
        Tier(3, "potent", 0.09, 0.12, 32),
        Tier(4, "tempered", 0.05, 0.09, 58),
        Tier(5, "faint", 0.03, 0.05, 100)
    )

    private val speedTiers = listOf(
        Tier(1, "sovereign", 0.12, 0.17, 7),
        Tier(2, "exalted", 0.09, 0.12, 16),
        Tier(3, "potent", 0.065, 0.09, 36),
        Tier(4, "tempered", 0.04, 0.065, 64),
        Tier(5, "faint", 0.02, 0.04, 110)
    )

    private val hybridTiers = listOf(
        Tier(1, "sovereign", 0.12, 0.17, 5),
        Tier(2, "exalted", 0.09, 0.12, 12),
        Tier(3, "potent", 0.065, 0.09, 28),
        Tier(4, "tempered", 0.04, 0.065, 56),
        Tier(5, "faint", 0.02, 0.04, 100)
    )

    internal val affixPool = listOf(
        affix("vital_temper", "Vital Temper", AffixKind.PREFIX, "damage", 115, weaponFamilies, commonTiers, "tconstruct:attack_damage"),
        affix("keened_edge", "Keened Edge", AffixKind.PREFIX, "speed", 95, weaponAndBowFamilies, speedTiers, "tconstruct:attack_speed"),
        affix("delvers_cut", "Delver's Cut", AffixKind.PREFIX, "mining", 125, setOf(PartFamily.TOOL_HEAD, PartFamily.BINDING), commonTiers, "tconstruct:mining_speed"),
        affix("patient_core", "Patient Core", AffixKind.PREFIX, "durability", 145, allFamilies, commonTiers, "tconstruct:durability"),
        affix("drawn_pulse", "Drawn Pulse", AffixKind.PREFIX, "draw", 110, setOf(PartFamily.BOW, PartFamily.HANDLE), speedTiers, "tconstruct:draw_speed"),
        affix("straight_shot", "Straight Shot", AffixKind.PREFIX, "projectile", 105, rangedFamilies + PartFamily.HANDLE, commonTiers, "tconstruct:projectile_damage"),
        affix("laminated_guard", "Laminated Guard", AffixKind.PREFIX, "armor", 130, setOf(PartFamily.ARMOR, PartFamily.BINDING, PartFamily.SHIELD), defenseTiers, "tconstruct:armor"),
        affix("tempered_marrow", "Tempered Marrow", AffixKind.PREFIX, "toughness", 95, setOf(PartFamily.ARMOR, PartFamily.HANDLE, PartFamily.SHIELD), defenseTiers, "tconstruct:armor_toughness"),
        affix("rooted_balance", "Rooted Balance", AffixKind.PREFIX, "knockback", 75, setOf(PartFamily.ARMOR, PartFamily.HANDLE, PartFamily.BINDING, PartFamily.SHIELD), defenseTiers, "tconstruct:knockback_resistance"),
        affix(
            "fontbound_assault",
            "Fontbound Assault",
            AffixKind.PREFIX,
            "damage_speed",
            42,
            weaponFamilies,
            hybridTiers,
            StatLine("tconstruct:attack_damage", 1.0),
            StatLine("tconstruct:attack_speed", 0.55)
        ),
        affix(
            "bowyers_lattice",
            "Bowyer's Lattice",
            AffixKind.PREFIX,
            "bow_hybrid",
            52,
            rangedFamilies,
            hybridTiers,
            StatLine("tconstruct:projectile_damage", 1.0),
            StatLine("tconstruct:draw_speed", 0.65)
        ),
        affix("of_the_red_line", "of the Red Line", AffixKind.SUFFIX, "damage_suffix", 90, weaponFamilies, commonTiers, "tconstruct:attack_damage"),
        affix("of_quick_hands", "of Quick Hands", AffixKind.SUFFIX, "speed_suffix", 95, weaponAndBowFamilies, speedTiers, "tconstruct:attack_speed"),
        affix("of_long_service", "of Long Service", AffixKind.SUFFIX, "durability_suffix", 135, allFamilies, commonTiers, "tconstruct:durability"),
        affix("of_the_still_breath", "of the Still Breath", AffixKind.SUFFIX, "draw_suffix", 90, setOf(PartFamily.BOW), speedTiers, "tconstruct:draw_speed"),
        affix("of_sure_arcs", "of Sure Arcs", AffixKind.SUFFIX, "projectile_suffix", 95, rangedFamilies, commonTiers, "tconstruct:projectile_damage"),
        affix("of_interlocked_rings", "of Interlocked Rings", AffixKind.SUFFIX, "armor_suffix", 110, armorFamilies + PartFamily.ARMOR, defenseTiers, "tconstruct:armor"),
        affix(
            "of_blood_and_breath",
            "of Blood and Breath",
            AffixKind.SUFFIX,
            "damage_durability_suffix",
            34,
            weaponFamilies,
            hybridTiers,
            StatLine("tconstruct:attack_damage", 0.8),
            StatLine("tconstruct:durability", 0.9)
        ),
        affix(
            "of_clean_geometry",
            "of Clean Geometry",
            AffixKind.SUFFIX,
            "mining_speed_suffix",
            38,
            setOf(PartFamily.TOOL_HEAD, PartFamily.BINDING),
            hybridTiers,
            StatLine("tconstruct:mining_speed", 0.85),
            StatLine("tconstruct:attack_speed", 0.45)
        ),
        affix(
            "of_bound_plates",
            "of Bound Plates",
            AffixKind.SUFFIX,
            "armor_knockback_suffix",
            40,
            setOf(PartFamily.ARMOR, PartFamily.SHIELD),
            hybridTiers,
            StatLine("tconstruct:armor", 0.75),
            StatLine("tconstruct:knockback_resistance", 0.9)
        ),
        affix(
            "of_the_taut_string",
            "of the Taut String",
            AffixKind.SUFFIX,
            "bow_speed_suffix",
            42,
            rangedFamilies,
            hybridTiers,
            StatLine("tconstruct:draw_speed", 0.8),
            StatLine("tconstruct:attack_speed", 0.55)
        ),
        affix("charward", "Charward", AffixKind.PREFIX, "autosmelt", 38, setOf(PartFamily.TOOL_HEAD), hybridTiers, modifier("tconstruct:autosmelt")),
        affix("waycleaver", "Waycleaver", AffixKind.PREFIX, "exchanging", 34, setOf(PartFamily.TOOL_HEAD, PartFamily.BINDING), hybridTiers, modifier("tconstruct:exchanging")),
        affix("sundercall", "Sundercall", AffixKind.PREFIX, "severing", 46, setOf(PartFamily.MELEE_HEAD), hybridTiers, modifier("tconstruct:severing")),
        affix("red_lantern", "Red Lantern", AffixKind.PREFIX, "sweeping", 42, setOf(PartFamily.MELEE_HEAD), hybridTiers, modifier("tconstruct:sweeping_edge")),
        affix("gorepoint", "Gorepoint", AffixKind.PREFIX, "piercing", 45, setOf(PartFamily.MELEE_HEAD, PartFamily.RANGED), hybridTiers, modifier("tconstruct:pierce")),
        affix("emberspite", "Emberspite", AffixKind.PREFIX, "fiery", 48, setOf(PartFamily.MELEE_HEAD, PartFamily.RANGED), hybridTiers, modifier("tconstruct:fiery")),
        affix("windward_guard", "Windward Guard", AffixKind.PREFIX, "wind_guard", 30, setOf(PartFamily.ARMOR), defenseTiers, "tconstruct:armor_toughness"),
        affix("heelspur", "Heelspur", AffixKind.PREFIX, "soulspeed", 32, setOf(PartFamily.ARMOR), hybridTiers, modifier("tconstruct:soulspeed")),
        affix("of_live_coals", "of Live Coals", AffixKind.SUFFIX, "tool_fire_suffix", 41, setOf(PartFamily.MELEE_HEAD, PartFamily.RANGED), hybridTiers, modifier("tconstruct:fiery")),
        affix("of_the_ash_path", "of the Ash Path", AffixKind.SUFFIX, "tool_route_suffix", 29, setOf(PartFamily.TOOL_HEAD, PartFamily.BINDING), hybridTiers, modifier("tconstruct:exchanging")),
        affix("of_held_breath", "of Held Breath", AffixKind.SUFFIX, "armor_air_suffix", 26, setOf(PartFamily.ARMOR), defenseTiers, "tconstruct:knockback_resistance"),
        affix("of_the_vaulted_shoulder", "of the Vaulted Shoulder", AffixKind.SUFFIX, "armor_guard_suffix", 25, armorFamilies, hybridTiers, modifier("tconstruct:reflecting"))
    )

    private val statDisplayNames = mapOf(
        "tconstruct:durability" to "Durability",
        "tconstruct:attack_damage" to "Attack Damage",
        "tconstruct:attack_speed" to "Attack Speed",
        "tconstruct:mining_speed" to "Mining Speed",
        "tconstruct:projectile_damage" to "Projectile Damage",
        "tconstruct:draw_speed" to "Draw Speed",
        "tconstruct:armor" to "Armor",
        "tconstruct:armor_toughness" to "Armor Toughness",
        "tconstruct:knockback_resistance" to "Knockback Resistance"
    )

    private val modifierDisplayNames = mapOf(
        "tconstruct:magnetic" to "Magnetic",
        "tconstruct:autosmelt" to "Autosmelt",
        "tconstruct:exchanging" to "Exchanging",
        "tconstruct:severing" to "Severing",
        "tconstruct:sweeping_edge" to "Sweeping Edge",
        "tconstruct:pierce" to "Piercing",
        "tconstruct:fiery" to "Fiery",
        "tconstruct:freezing" to "Freezing",
        "tconstruct:scope" to "Scope",
        "tconstruct:sinistral" to "Sinistral",
        "tconstruct:momentum" to "Momentum",
        "tconstruct:dwarven" to "Dwarven",
        "tconstruct:soulspeed" to "Soul Speed",
        "tconstruct:reflecting" to "Reflecting",
        "tconstruct:shield_strap" to "Shield Strap",
        "tconstruct:offhanded" to "Offhanded"
    )

    internal fun rollAffixedPart(
        random: RandomSource,
        origin: AffixOrigin = AffixOrigin.GLOBAL,
        provenance: String = "unknown"
    ): ItemStack? {
        if (!ModList.get().isLoaded(TCON_MODID) || !MaterialRegistry.isFullyLoaded()) return null
        val exclusiveRoll = origin != AffixOrigin.GLOBAL && random.nextFloat() < 0.35f
        var candidates = partCandidates(origin, exclusiveRoll)
        if (candidates.isEmpty() && exclusiveRoll) {
            candidates = partCandidates(origin, false)
        }
        if (candidates.isEmpty()) return null

        val candidate = weightedPick(candidates, random) { it.profile.weight } ?: return null
        val material = rollCompatibleMaterial(candidate.materialsByTier, tierWeights(origin), random) ?: return null
        val stack = candidate.item.withMaterial(material.identifier)
        if (candidate.item.getMaterial(stack) == IMaterial.UNKNOWN_ID) return null
        val sourcePart = ForgeRegistries.ITEMS.getKey(stack.item)?.toString() ?: candidate.profile.itemId
        val affixes = rollAffixes(
            sourcePart, candidate.profile.family, random, origin,
            targetCount = if (origin == AffixOrigin.GLOBAL) null else fontAffixCount(random.nextFloat()),
            lucky = origin != AffixOrigin.GLOBAL,
            guaranteeOriginAffix = origin != AffixOrigin.GLOBAL
        )
        writeToolAffixes(stack, affixes)
        AffixCrafting.stampNatural(stack, origin, provenance, random)
        return stack
    }

    @SubscribeEvent
    fun onItemCrafted(event: PlayerEvent.ItemCraftedEvent) {
        if (event.entity.level().isClientSide || !ModList.get().isLoaded(TCON_MODID)) return
        val result = event.crafting
        if (!isBuiltTConTool(result)) return
        val station = event.inventory as? ITinkerStationContainer
        // The native station result is already affixed before pickup (including shift-click).
        if (station == null) transferAffixes(result, collectInputStacks(event.inventory))
        else if (station !is TinkerStationContainerWrapper) transferStationAffixes(result, station)
    }

    @SubscribeEvent
    fun onTooltip(event: ItemTooltipEvent) {
        val affixes = existingToolAffixes(event.itemStack)
        if (affixes.isEmpty()) return
        event.toolTip += Component.translatable("tooltip.part_affixes.affixes").withStyle(ChatFormatting.DARK_RED)
        affixes.forEach { affix ->
            event.toolTip += Component.literal(formatAffixLine(affix)).withStyle(
                when (affix.getString("kind")) {
                    AffixKind.PREFIX.id -> ChatFormatting.RED
                    AffixKind.IMPLICIT.id -> ChatFormatting.GOLD
                    else -> ChatFormatting.LIGHT_PURPLE
                }
            )
            event.toolTip.addAll(affixDescriptions(affix))
        }
        val tag = event.itemStack.tag ?: return
        tag.getString(AffixCrafting.PROVENANCE_TAG).takeIf(String::isNotBlank)?.let { provenance ->
            val origin = tag.getString(AffixCrafting.ORIGIN_TAG).ifBlank { AffixOrigin.GLOBAL.id }
            event.toolTip += Component.literal("Found in $origin · $provenance").withStyle(ChatFormatting.DARK_GRAY)
        }
        if (tag.getBoolean(AffixCrafting.MUTATION_LOCKED_TAG)) {
            event.toolTip += Component.literal("Mutation locked").withStyle(ChatFormatting.DARK_RED)
        } else if (tag.getBoolean(AffixCrafting.SALVAGE_SPENT_TAG)) {
            event.toolTip += Component.literal("Salvage spent").withStyle(ChatFormatting.DARK_GRAY)
        } else if (!tag.getBoolean(AffixCrafting.NATURAL_TAG)) {
            event.toolTip += Component.literal("Forged").withStyle(ChatFormatting.GRAY)
        }
        event.toolTip += Component.translatable("tooltip.part_affixes.salvage_hint").withStyle(ChatFormatting.DARK_GRAY)
    }

    internal fun rollAffixes(
        sourcePart: String,
        family: PartFamily,
        random: RandomSource,
        origin: AffixOrigin = AffixOrigin.GLOBAL,
        targetCount: Int? = null,
        lucky: Boolean = false,
        guaranteeOriginAffix: Boolean = false
    ): List<CompoundTag> {
        val desiredCount = targetCount?.coerceIn(1, 6) ?: affixCountForRoll(random.nextFloat())
        val chosen = mutableListOf<AffixDefinition>()
        var prefixCount = 0
        var suffixCount = 0

        if (guaranteeOriginAffix) {
            val exclusive = affixPool.filter { it.allows(family) && AffixOrigins.isExclusiveAffix(origin, it.id) }
            weightedPick(exclusive, random) { it.weight }?.let { definition ->
                chosen += definition
                when (definition.kind) {
                    AffixKind.PREFIX -> prefixCount++
                    AffixKind.SUFFIX -> suffixCount++
                    AffixKind.IMPLICIT -> Unit
                }
            }
        }

        repeat(desiredCount * 10) {
            if (chosen.size >= desiredCount) return@repeat
            val usedGroups = chosen.map { it.group }.toSet()
            val candidates = affixPool.filter { definition ->
                definition.allows(family) &&
                    AffixOrigins.allowsAffix(origin, definition.id) &&
                    definition.group !in usedGroups &&
                    when (definition.kind) {
                        AffixKind.PREFIX -> prefixCount < MAX_PREFIXES
                        AffixKind.SUFFIX -> suffixCount < MAX_SUFFIXES
                        AffixKind.IMPLICIT -> false
                    }
            }
            val definition = weightedPick(candidates, random) { it.weight } ?: return@repeat
            chosen += definition
            when (definition.kind) {
                AffixKind.PREFIX -> prefixCount++
                AffixKind.SUFFIX -> suffixCount++
                AffixKind.IMPLICIT -> Unit
            }
        }

        return chosen.map { rollDefinition(it, sourcePart, random, lucky) }
    }

    internal fun rollAdditionalAffix(
        sourcePart: String,
        family: PartFamily,
        existing: List<CompoundTag>,
        random: RandomSource,
        origin: AffixOrigin
    ): CompoundTag? {
        val prefixCount = existing.count { it.getString("kind") == AffixKind.PREFIX.id }
        val suffixCount = existing.count { it.getString("kind") == AffixKind.SUFFIX.id }
        val groups = existing.map { it.getString("group") }.filter(String::isNotBlank).toSet()
        val definitions = affixPool.filter { definition ->
            definition.allows(family) && AffixOrigins.allowsAffix(origin, definition.id) && definition.group !in groups &&
                when (definition.kind) {
                    AffixKind.PREFIX -> prefixCount < MAX_PREFIXES
                    AffixKind.SUFFIX -> suffixCount < MAX_SUFFIXES
                    AffixKind.IMPLICIT -> false
                }
        }
        return weightedPick(definitions, random) { it.weight }?.let { rollDefinition(it, sourcePart, random, false) }
    }

    internal fun rollAffixSide(
        sourcePart: String,
        family: PartFamily,
        kind: AffixKind,
        count: Int,
        preserved: List<CompoundTag>,
        random: RandomSource,
        origin: AffixOrigin
    ): List<CompoundTag> {
        val chosen = mutableListOf<AffixDefinition>()
        val usedGroups = preserved.map { it.getString("group") }.filter(String::isNotBlank).toMutableSet()
        repeat(count.coerceIn(1, 3) * 10) {
            if (chosen.size >= count.coerceIn(1, 3)) return@repeat
            val candidates = affixPool.filter { definition ->
                definition.kind == kind && definition.allows(family) && AffixOrigins.allowsAffix(origin, definition.id) && definition.group !in usedGroups
            }
            val picked = weightedPick(candidates, random) { it.weight } ?: return@repeat
            chosen += picked
            usedGroups += picked.group
        }
        return chosen.map { rollDefinition(it, sourcePart, random, false) }
    }

    internal fun rollConfiguredTier(random: RandomSource, weights: List<Int> = TConAffixConfig.tierWeights()): Int? {
        return weightedPick(weights.mapIndexed { index, weight -> (index + 1) to weight }, random) { it.second }?.first
    }

    internal fun configuredMaterialIds(tier: Int): List<MaterialId> {
        return TConAffixConfig.materialsForTier(tier).mapNotNull(MaterialId::tryParse)
    }

    internal fun viableMaterialsByTier(part: ToolPartItem, origin: AffixOrigin): Map<Int, List<IMaterial>> {
        if (!MaterialRegistry.isFullyLoaded()) return emptyMap()
        val registry = MaterialRegistry.getInstance()
        return (1..4).associateWith { tier ->
            AffixOrigins.materialIds(origin, tier).mapNotNull(MaterialId::tryParse).mapNotNull { id ->
                registry.getMaterial(id).takeUnless { material ->
                    material == IMaterial.UNKNOWN || material.isHidden || !part.canUseMaterial(material)
                }
            }
        }
    }

    internal fun tierWeights(origin: AffixOrigin): List<Int> =
        if (origin == AffixOrigin.GLOBAL) TConAffixConfig.tierWeights() else listOf(4500, 3500, 1700, 300)

    internal fun <T> rollCompatibleMaterial(
        candidatesByTier: Map<Int, List<T>>,
        weights: List<Int>,
        random: RandomSource
    ): T? {
        val viableTiers = (1..4).mapNotNull { tier ->
            val candidates = candidatesByTier[tier].orEmpty()
            val weight = weights.getOrElse(tier - 1) { 0 }.coerceAtLeast(0)
            if (candidates.isEmpty() || weight == 0) null else Triple(tier, candidates, weight)
        }
        val selected = weightedPick(viableTiers, random) { it.third } ?: return null
        return selected.second[random.nextInt(selected.second.size)]
    }

    internal fun hasPositiveWeightedMaterials(materialsByTier: Map<Int, List<IMaterial>>, origin: AffixOrigin): Boolean {
        val weights = tierWeights(origin)
        return (1..4).any { tier -> materialsByTier[tier].orEmpty().isNotEmpty() && weights.getOrElse(tier - 1) { 0 } > 0 }
    }

    private fun partCandidates(origin: AffixOrigin, exclusive: Boolean): List<PartCandidate> {
        return allPartProfiles
            .filter { AffixOrigins.allowsPart(origin, it.itemId, exclusive) }
            .mapNotNull { profile ->
                val item = ForgeRegistries.ITEMS.getValue(ResourceLocation.tryParse(profile.itemId) ?: return@mapNotNull null)
                    ?.takeUnless { it.defaultInstance.isEmpty } as? ToolPartItem
                    ?: return@mapNotNull null
                val materialsByTier = viableMaterialsByTier(item, origin)
                if (!hasPositiveWeightedMaterials(materialsByTier, origin)) return@mapNotNull null
                PartCandidate(profile, item, materialsByTier)
            }
    }

    internal fun affixCountForRoll(roll: Float): Int {
        return when {
            roll < 0.03f -> 6
            roll < 0.10f -> 5
            roll < 0.25f -> 4
            roll < 0.50f -> 3
            roll < 0.78f -> 2
            else -> 1
        }
    }

    internal fun fontAffixCount(roll: Float): Int = when {
        roll < 0.05f -> 6
        roll < 0.15f -> 5
        roll < 0.35f -> 4
        roll < 0.65f -> 3
        else -> 2
    }

    internal fun createAffix(definition: AffixDefinition, tier: Tier, sourcePart: String, random: RandomSource): CompoundTag {
        val rolls = definition.stats.map { line ->
            val percent = randomPercent(random, tier.minPercent, tier.maxPercent) * line.scale
            line.stat to percent
        }
        return CompoundTag().apply {
            putString("id", definition.id)
            putString("name", definition.name)
            putString("kind", definition.kind.id)
            putString("group", definition.group)
            putString("tier_name", tier.name)
            putInt("tier", tier.rank)
            putString("source_part", sourcePart)
            put("rolls", rollList(rolls))
            if (definition.modifiers.isNotEmpty()) {
                put("modifier_grants", modifierList(definition.modifiers))
            }
        }
    }

    /** A detached result for both the panel and pickup; never mutate an input while previewing. */
    @JvmStatic
    fun affixedStationResult(result: ItemStack, inventory: ITinkerStationContainer): ItemStack? {
        if (!isBuiltTConTool(result)) return null
        if (result.tag?.contains(SOURCE_AFFIXES_TAG) != true && (0 until inventory.inputCount).none {
                inventory.getInput(it).tag?.contains(AFFIXES_TAG) == true
            }) return null
        return result.copy().takeIf { transferStationAffixes(it, inventory) }
    }

    private fun transferStationAffixes(result: ItemStack, inventory: ITinkerStationContainer): Boolean {
        val layout = partLayout(result)
        val original = inventory.tinkerableStack
        val after = ToolStack.from(result)
        if (original.isEmpty) {
            val parts = layout.indices.mapNotNull { slot ->
                val input = inventory.getInput(slot)
                val part = input.item as? IToolPart ?: return@mapNotNull null
                if (input.isEmpty || partId(input.item) != layout[slot] || slot >= after.materials.size() ||
                    !after.getMaterial(slot).sameVariant(part.getMaterial(input))) null else slot to input
            }.toMap()
            return replacePartAffixes(result, layout, parts)
        }
        // Forge fires before inputs are consumed. Use the material transition TCon actually
        // committed, not the input position alone: matching duplicate parts can be in either slot,
        // and an identical material can be consumed purely for repair without replacing the part.
        if (original.item != result.item || !isBuiltTConTool(original)) return false
        val before = ToolStack.from(original)
        if (before.materials.size() != after.materials.size()) return false
        val changed = (0 until after.materials.size()).singleOrNull { slot ->
            !before.getMaterial(slot).sameVariant(after.getMaterial(slot).variant)
        } ?: return false
        val input = (0 until inventory.inputCount).map(inventory::getInput).filterNot(ItemStack::isEmpty).singleOrNull() ?: return false
        val part = input.item as? IToolPart ?: return false
        if (partId(input.item) != layout.getOrNull(changed) || !after.getMaterial(changed).sameVariant(part.getMaterial(input))) return false
        return replacePartAffixes(result, layout, mapOf(changed to input))
    }

    internal fun transferAffixes(result: ItemStack, inputs: Iterable<ItemStack>): Boolean {
        if (!isBuiltTConTool(result)) return false
        val layout = partLayout(result)
        val parts = mutableMapOf<Int, ItemStack>()
        inputs.forEachIndexed { index, input ->
            if (input.isEmpty || input.item !is IToolPart) return@forEachIndexed
            val id = partId(input.item)
            val slot = index.takeIf { it !in parts && layout.getOrNull(it) == id }
                ?: layout.indices.singleOrNull { it !in parts && layout[it] == id }
            if (slot != null) parts[slot] = input
        }
        return replacePartAffixes(result, layout, parts)
    }

    private fun partLayout(result: ItemStack): List<String> = ToolPartsHook.parts(ToolStack.from(result).definition)
        .map { partId(it.asItem()) }

    private fun partId(item: Item): String = ForgeRegistries.ITEMS.getKey(item)?.toString().orEmpty()

    private fun replacePartAffixes(result: ItemStack, layout: List<String>, replacements: Map<Int, ItemStack>): Boolean {
        if (replacements.isEmpty()) return false
        val original = readAffixes(result, SOURCE_AFFIXES_TAG)
        val incoming = replacements.toSortedMap().flatMap { (slot, part) ->
            existingToolAffixes(part).onEach { it.putString("source_part", layout[slot]); it.putInt(SOURCE_SLOT, slot) }
        }
        if (original.isEmpty() && incoming.isEmpty()) return false
        val source = mergePartSources(layout, original, incoming, replacements.keys)
        // Keep source rolls, including currently inactive hybrid lines. Re-evaluate all surviving
        // sources against the finished tool, rather than adding/subtracting from its old stats.
        val stats = if (source.isEmpty()) StatsNBT.EMPTY else unaffixedStats(result)
        val active = source.mapNotNull { filterAffixForTool(it, result, stats) }
        writeAffixes(result, SOURCE_AFFIXES_TAG, source)
        writeToolAffixes(result, active)
        applyAffixEffects(result, active)
        return true
    }

    internal fun mergePartSources(layout: List<String>, existing: List<CompoundTag>, incoming: List<CompoundTag>,
                                  replacingSlots: Set<Int>): List<CompoundTag> {
        fun slot(affix: CompoundTag): Int? = affix.getInt(SOURCE_SLOT).takeIf {
            affix.contains(SOURCE_SLOT, Tag.TAG_INT.toInt()) && layout.getOrNull(it) == affix.getString("source_part")
        }
        val remaining = existing.filter { affix -> slot(affix)?.let { it !in replacingSlots } == true }
        val added = incoming.filter { affix -> slot(affix)?.let { it in replacingSlots } == true }
        return (remaining + added).sortedBy { it.getInt(SOURCE_SLOT) }.map(CompoundTag::copy)
    }

    private fun unaffixedStats(result: ItemStack): StatsNBT {
        val tool = ToolStack.from(result)
        val upgrades = tool.getUpgrades()
        var ordinary = upgrades
        val driver = AffixModifiers.STAT_DRIVER.id
        val driverLevel = upgrades.getLevel(driver)
        if (driverLevel > 0) ordinary = ordinary.withoutModifier(driver, driverLevel)
        ownedModifierLevels(tool).forEach { (id, owned) ->
            val modifier = ModifierId.tryParse(id) ?: return@forEach
            val level = minOf(owned, ordinary.getLevel(modifier))
            if (level > 0) ordinary = ordinary.withoutModifier(modifier, level)
        }
        if (ordinary === upgrades) return tool.stats
        // A previous grant can itself affect stats. Eligibility for the new sources must use the
        // final materials and ordinary upgrades, not the previous affix projection on the recipe result.
        return tool.copy().also { it.setUpgrades(ordinary) }.stats
    }

    private fun filterAffixForTool(affix: CompoundTag, result: ItemStack, stats: StatsNBT): CompoundTag? {
        val filteredRolls = rolls(affix).filter { (id, percent) ->
            val stat = numericAffixStat(id)
            // TCon elides default-valued stats from NBT, so tag presence is not eligibility.
            stat != null && stat.supports(result.item) && stats.get(stat).toDouble() > 0.0 && validRoll(percent)
        }
        val filteredModifiers = grantedModifiers(affix).filter { grant ->
            val id = ModifierId.tryParse(grant.id)
            id != null && ModifierManager.INSTANCE.contains(id) && modifierApplicable(grant.id, result)
        }
        if (filteredRolls.isEmpty() && filteredModifiers.isEmpty()) return null
        return affix.copy().apply {
            put("rolls", rollList(filteredRolls))
            if (filteredModifiers.isEmpty()) remove("modifier_grants")
            else put("modifier_grants", modifierList(filteredModifiers))
        }
    }

    // Alternatives are ORed; tags within one alternative must all match. A new affix may reuse
    // any registered stat or existing grant rule; only genuinely new grants need a tool policy.
    private val grantPolicies = buildMap<String, List<List<String>>> {
        fun rule(ids: List<String>, vararg alternatives: String) {
            ids.forEach { id -> put("tconstruct:$id", alternatives.map(::listOf)) }
        }
        rule(listOf("magnetic"), "melee/weapon", "harvest", "armor/worn")
        rule(listOf("autosmelt"), "harvest", "fishing_rods")
        rule(listOf("exchanging", "momentum", "dwarven"), "harvest")
        rule(listOf("severing", "pierce"), "melee", "ranged/launcher")
        rule(listOf("sweeping_edge"), "melee/sword")
        rule(listOf("fiery", "freezing"), "melee", "ranged/bows", "fishing_rods", "armor/worn", "shields")
        rule(listOf("scope"), "interactable/charge")
        rule(listOf("soulspeed"), "armor/boots")
        rule(listOf("reflecting"), "shields")
        rule(listOf("shield_strap"), "armor/leggings")
        rule(listOf("offhanded"), "interactable/charge/modifier")
        put("tconstruct:sinistral", listOf(listOf("ranged/crossbows", "interactable/left")))
    }

    // Resolve registry tags only when an actual tool is checked; pure affix operations do not
    // require Minecraft registries to have bootstrapped yet.
    private val grantRequirements by lazy {
        grantPolicies.mapValues { (_, alternatives) -> alternatives.map { tags -> tags.map(::modifiableTag) } }
    }

    private fun modifiableTag(path: String): TagKey<Item> = TagKey.create(Registries.ITEM, ResourceLocation("tconstruct", "modifiable/$path"))

    internal fun hasGrantPolicy(id: String): Boolean = id in grantPolicies

    internal fun modifierApplicable(id: String, stack: ItemStack): Boolean =
        grantRequirements[id]?.any { alternative -> alternative.all { stack.`is`(it) } } == true

    private fun validRoll(percent: Double): Boolean = percent.isFinite() && percent > -1.0

    internal fun multiplierTag(affixes: List<CompoundTag>): CompoundTag {
        return CompoundTag().apply {
            affixes
                .flatMap(::rolls)
                .filter { validRoll(it.second) }
                .groupBy { it.first }
                .forEach { (stat, statRolls) ->
                    val multiplier = statRolls.fold(1.0) { acc, (_, percent) -> acc * (1.0 + percent) }.toFloat()
                    if (multiplier.isFinite() && multiplier > 0.0f) putFloat(stat, multiplier)
                }
        }
    }

    private fun collectInputStacks(inventory: Container): List<ItemStack> {
        val stacks = mutableListOf<ItemStack>()
        for (slot in 0 until inventory.containerSize) {
            stacks += inventory.getItem(slot)
        }
        return stacks
    }

    internal fun existingToolAffixes(stack: ItemStack): List<CompoundTag> = readAffixes(stack, AFFIXES_TAG)

    private fun readAffixes(stack: ItemStack, key: String): List<CompoundTag> {
        val list = stack.tag?.getList(key, Tag.TAG_COMPOUND.toInt()) ?: return emptyList()
        return buildList {
            for (index in 0 until list.size) {
                val affix = list.getCompound(index)
                if (affix.contains("rolls", Tag.TAG_LIST.toInt())) add(affix.copy())
            }
        }
    }

    internal fun writeToolAffixes(stack: ItemStack, affixes: List<CompoundTag>) = writeAffixes(stack, AFFIXES_TAG, affixes)

    private fun writeAffixes(stack: ItemStack, key: String, affixes: List<CompoundTag>) {
        if (affixes.isEmpty()) {
            stack.tag?.remove(key)
            return
        }
        val list = ListTag()
        affixes.forEach { list.add(it.copy()) }
        stack.orCreateTag.put(key, list)
    }

    internal fun grantedModifiers(affix: CompoundTag): List<ModifierGrant> {
        if (!affix.contains("modifier_grants", Tag.TAG_LIST.toInt())) return emptyList()
        val list = affix.getList("modifier_grants", Tag.TAG_COMPOUND.toInt())
        return buildList {
            for (index in 0 until list.size) {
                val entry = list.getCompound(index)
                val id = entry.getString("id")
                val level = entry.getInt("level")
                if (id.isNotBlank() && level > 0) {
                    add(ModifierGrant(id, level))
                }
            }
        }
    }

    internal fun aggregateGrantedModifierLevels(affixes: List<CompoundTag>): Map<String, Int> {
        return buildMap {
            affixes.flatMap(::grantedModifiers).forEach { grant ->
                put(grant.id, (get(grant.id) ?: 0) + grant.level)
            }
        }
    }

    internal fun applyAffixEffects(stack: ItemStack, nextAffixes: List<CompoundTag>) {
        if (!isBuiltTConTool(stack)) return
        val next = aggregateGrantedModifierLevels(nextAffixes).filterKeys { id ->
            val modifierId = ModifierId.tryParse(id)
            modifierId != null && modifierId != AffixModifiers.STAT_DRIVER.id && ModifierManager.INSTANCE.contains(modifierId)
        }
        val tool = ToolStack.from(stack)
        val previous = ownedModifierLevels(tool)
        val multipliers = multiplierTag(nextAffixes)
        if (multipliers.isEmpty) tool.persistentData.remove(AffixModifiers.MULTIPLIERS_KEY)
        else tool.persistentData.put(AffixModifiers.MULTIPLIERS_KEY, multipliers)
        writeOwnedModifierLevels(tool, next)

        val statDriver = AffixModifiers.STAT_DRIVER.id
        var upgrades = tool.getUpgrades()
        (previous.keys + next.keys).forEach { id ->
            val modifierId = ModifierId.tryParse(id) ?: return@forEach
            if (modifierId == statDriver || !ModifierManager.INSTANCE.contains(modifierId)) return@forEach
            val currentLevel = upgrades.getLevel(modifierId)
            val delta = ownedLevelDelta(currentLevel, previous[id] ?: 0, next[id] ?: 0)
            if (delta > 0) upgrades = upgrades.withModifier(modifierId, delta)
            else if (delta < 0) upgrades = upgrades.withoutModifier(modifierId, -delta)
        }

        val driverLevel = upgrades.getLevel(statDriver)
        val desired = if (multipliers.isEmpty) 0 else 1
        if (driverLevel < desired) upgrades = upgrades.withModifier(statDriver, desired - driverLevel)
        else if (driverLevel > desired) upgrades = upgrades.withoutModifier(statDriver, driverLevel - desired)
        // One rebuild from the final grant set avoids intermediate stats and scales with more grants.
        tool.setUpgrades(upgrades)
    }

    internal fun ownedLevelDelta(currentLevel: Int, storedOwnedLevel: Int, desiredOwnedLevel: Int): Int {
        val effectiveOwned = minOf(storedOwnedLevel.coerceAtLeast(0), currentLevel.coerceAtLeast(0))
        val baseLevel = currentLevel.coerceAtLeast(0) - effectiveOwned
        val targetLevel = baseLevel + desiredOwnedLevel.coerceAtLeast(0)
        return targetLevel - currentLevel.coerceAtLeast(0)
    }

    internal fun ownedModifierLevels(tool: ToolStack): Map<String, Int> {
        val tag = tool.persistentData.getCompound(AffixModifiers.OWNED_MODIFIERS_KEY)
        return tag.allKeys.mapNotNull { id -> tag.getInt(id).takeIf { it > 0 }?.let { id to it } }.toMap()
    }

    internal fun writeOwnedModifierLevels(tool: ToolStack, levels: Map<String, Int>) {
        if (levels.isEmpty()) {
            tool.persistentData.remove(AffixModifiers.OWNED_MODIFIERS_KEY)
            return
        }
        tool.persistentData.put(AffixModifiers.OWNED_MODIFIERS_KEY, CompoundTag().apply {
            levels.forEach { (id, level) -> if (level > 0) putInt(id, level) }
        })
    }

    internal fun rolls(affix: CompoundTag): List<Pair<String, Double>> {
        val list = affix.getList("rolls", Tag.TAG_COMPOUND.toInt())
        return buildList {
            for (index in 0 until list.size) {
                val roll = list.getCompound(index)
                val stat = roll.getString("stat")
                if (stat.isNotBlank() && roll.contains("percent", Tag.TAG_DOUBLE.toInt())) add(stat to roll.getDouble("percent"))
            }
        }
    }

    internal fun definition(id: String): AffixDefinition? = affixPool.firstOrNull { it.id == id }

    internal fun partProfile(stack: ItemStack): PartProfile? {
        val id = ForgeRegistries.ITEMS.getKey(stack.item)?.toString() ?: return null
        return allPartProfiles.firstOrNull { it.itemId == id }
    }

    private fun isBuiltTConTool(stack: ItemStack): Boolean =
        !stack.isEmpty && stack.item is IModifiable && ToolStack.isInitialized(stack)

    private fun affix(
        id: String,
        name: String,
        kind: AffixKind,
        group: String,
        weight: Int,
        families: Set<PartFamily>,
        tiers: List<Tier>,
        stat: String
    ): AffixDefinition {
        return affix(id, name, kind, group, weight, families, tiers, StatLine(stat))
    }

    private fun affix(
        id: String,
        name: String,
        kind: AffixKind,
        group: String,
        weight: Int,
        families: Set<PartFamily>,
        tiers: List<Tier>,
        vararg stats: StatLine
    ): AffixDefinition {
        return affix(id, name, kind, group, weight, families, tiers, stats = stats.toList(), modifiers = emptyList())
    }

    private fun affix(
        id: String,
        name: String,
        kind: AffixKind,
        group: String,
        weight: Int,
        families: Set<PartFamily>,
        tiers: List<Tier>,
        vararg modifiers: ModifierGrant
    ): AffixDefinition {
        return affix(id, name, kind, group, weight, families, tiers, stats = emptyList(), modifiers = modifiers.toList())
    }

    private fun affix(
        id: String,
        name: String,
        kind: AffixKind,
        group: String,
        weight: Int,
        families: Set<PartFamily>,
        tiers: List<Tier>,
        stats: List<StatLine>,
        modifiers: List<ModifierGrant>
    ): AffixDefinition {
        require(weight > 0) { "Affix $id must have positive weight" }
        require(stats.isNotEmpty() || modifiers.isNotEmpty()) { "Affix $id must modify stats or grant modifiers" }
        require(tiers.isNotEmpty()) { "Affix $id must have tiers" }
        return AffixDefinition(id, name, kind, group, weight, families, stats, modifiers, tiers)
    }

    private fun modifier(id: String, level: Int = 1): ModifierGrant {
        require(level > 0) { "Modifier $id must have positive level" }
        return ModifierGrant(id, level)
    }

    internal fun rollList(rolls: List<Pair<String, Double>>): ListTag {
        return ListTag().apply {
            rolls.forEach { (stat, percent) ->
                add(CompoundTag().apply {
                    putString("stat", stat)
                    putDouble("percent", percent)
                })
            }
        }
    }

    private fun rollDefinition(definition: AffixDefinition, sourcePart: String, random: RandomSource, lucky: Boolean): CompoundTag {
        val tier = if (definition.stats.isEmpty()) uniqueModifierTier else {
            val tiers = if (lucky) definition.tiers.filter { it.rank <= 3 } else definition.tiers
            weightedPick(tiers, random) { tier -> if (lucky) (4 - tier.rank).coerceAtLeast(1) else tier.weight }
                ?: tiers.last()
        }
        return createAffix(definition, tier, sourcePart, random)
    }

    private fun modifierList(modifiers: List<ModifierGrant>): ListTag {
        return ListTag().apply {
            modifiers.forEach { grant ->
                add(CompoundTag().apply {
                    putString("id", grant.id)
                    putInt("level", grant.level)
                })
            }
        }
    }

    private fun rollsDisplay(affix: CompoundTag): String {
        val stats = rolls(affix).map { (stat, percent) ->
            "+${(percent * 100.0).roundToInt()}% ${statDisplayName(stat)}"
        }
        val modifiers = grantedModifiers(affix).map { grant ->
            "${modifierDisplayName(grant.id)} ${romanNumeral(grant.level)}"
        }
        return (stats + modifiers).joinToString(", ")
    }

    internal fun affixDescriptions(affix: CompoundTag): List<Component> = buildList {
        fun describe(type: String, id: String, fallback: String) {
            val key = ResourceLocation.tryParse(id)?.toLanguageKey(type)?.plus(".description")
            val text = if (key == null) Component.literal(fallback) else Component.translatableWithFallback(key, fallback)
            add(text.withStyle(ChatFormatting.GRAY))
        }
        for ((id, _) in rolls(affix)) {
            describe("tool_stat", id, "Increases ${statDisplayName(id)} on compatible equipment.")
        }
        for (grant in grantedModifiers(affix)) {
            describe("modifier", grant.id, "Grants ${modifierDisplayName(grant.id)} on compatible equipment.")
        }
    }

    internal fun formatAffixLine(affix: CompoundTag): String {
        val tier = affix.getInt("tier").takeIf { it > 0 }?.let { "T$it " } ?: ""
        val stored = affix.getString("name")
        val id = if (':' in stored) ResourceLocation.tryParse(stored) else null
        val name = if (id != null) affixPool.firstOrNull { it.id == id.path }?.name ?: statDisplayName(stored)
                   else stored.ifBlank { "Font Affix" }
        return "$tier$name: ${rollsDisplay(affix)}"
    }

    private fun statDisplayName(stat: String): String {
        return statDisplayNames[stat]
            ?: stat.substringAfter(':')
                .replace('_', ' ')
                .split(' ')
                .joinToString(" ") { word -> word.replaceFirstChar { it.titlecase() } }
    }

    private fun modifierDisplayName(id: String): String {
        return modifierDisplayNames[id]
            ?: id.substringAfter(':')
                .replace('_', ' ')
                .split(' ')
                .joinToString(" ") { word -> word.replaceFirstChar { it.titlecase() } }
    }

    private fun romanNumeral(value: Int): String {
        return when (value.coerceAtLeast(1)) {
            1 -> "I"
            2 -> "II"
            3 -> "III"
            4 -> "IV"
            5 -> "V"
            else -> value.toString()
        }
    }

    private fun randomPercent(random: RandomSource, min: Double, max: Double): Double {
        return min + (random.nextDouble() * (max - min))
    }

    private fun <T> weightedPick(values: List<T>, random: RandomSource, weight: (T) -> Int): T? {
        val totalWeight = values.sumOf { weight(it).coerceAtLeast(0) }
        if (totalWeight <= 0) return null
        var cursor = random.nextInt(totalWeight)
        values.forEach { value ->
            cursor -= weight(value).coerceAtLeast(0)
            if (cursor < 0) return value
        }
        return values.lastOrNull()
    }
}
