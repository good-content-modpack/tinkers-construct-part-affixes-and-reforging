package com.goodcontent.partaffixes

import com.goodcontent.partaffixes.TConAffixRewards.AffixKind
import com.goodcontent.partaffixes.TConAffixRewards.PartFamily
import com.mojang.authlib.GameProfile
import com.mojang.logging.LogUtils
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.TagKey
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED
import net.minecraft.world.item.ItemStack
import net.minecraftforge.event.ForgeEventFactory
import net.minecraftforge.registries.ForgeRegistries
import slimeknights.tconstruct.library.materials.MaterialRegistry
import slimeknights.tconstruct.library.materials.definition.IMaterial
import slimeknights.tconstruct.library.materials.definition.MaterialId
import slimeknights.tconstruct.library.materials.definition.MaterialVariant
import slimeknights.tconstruct.library.materials.stats.IMaterialStats
import slimeknights.tconstruct.library.modifiers.ModifierId
import slimeknights.tconstruct.library.modifiers.ModifierManager
import slimeknights.tconstruct.library.recipe.material.MaterialRecipe
import slimeknights.tconstruct.library.recipe.tinkerstation.ITinkerStationContainer
import slimeknights.tconstruct.library.recipe.tinkerstation.building.ToolBuildingRecipe
import slimeknights.tconstruct.library.tools.definition.module.material.ToolMaterialHook
import slimeknights.tconstruct.library.tools.definition.module.material.ToolPartsHook
import slimeknights.tconstruct.library.tools.item.IModifiable
import slimeknights.tconstruct.library.tools.nbt.MaterialNBT
import slimeknights.tconstruct.library.tools.nbt.ToolStack
import slimeknights.tconstruct.library.tools.part.IToolPart
import slimeknights.tconstruct.library.tools.stat.FloatToolStat
import slimeknights.tconstruct.library.tools.stat.ToolStatId
import slimeknights.tconstruct.library.tools.stat.ToolStats
import slimeknights.tconstruct.tables.TinkerTables
import slimeknights.tconstruct.tables.block.entity.table.TinkerStationBlockEntity
import slimeknights.tconstruct.tables.recipe.TinkerStationPartSwapping
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/** Native integration coverage; the oracle never invokes the affix filter, aggregator, or stat hook. */
internal object TConAffixMatrixGameTests {
    enum class Lane { SINGLE_TIERS, PAIRS, LOADOUTS }

    private val log = LogUtils.getLogger()
    private val unique = TConAffixRewards.Tier(0, "unique", 0.0, 0.0, 1)
    private val mutationTier = TConAffixRewards.Tier(0, "mutated", 0.22, 0.32, 1)
    private val implicitSeed by lazy { (0L..100_000L).first { RandomSource.create(it).nextFloat() < 0.35f } }
    // Mutation implicits are not in the ordinary roll pool. Declare their contract separately and
    // produce the actual implicit through the currency operation, with its required companion affixes.
    private val mutations = mapOf(
        PartFamily.MELEE_HEAD to "attack_damage",
        PartFamily.TOOL_HEAD to "mining_speed",
        PartFamily.HANDLE to "durability",
        PartFamily.BINDING to "durability",
        PartFamily.BOW to "draw_speed",
        PartFamily.RANGED to "projectile_damage",
        PartFamily.ARMOR to "armor_toughness",
        PartFamily.SHIELD to "knockback_resistance"
    ).mapValues { (family, stat) ->
        TConAffixRewards.AffixDefinition("mutation:${family.name.lowercase()}", "Ruin-Touched", AffixKind.IMPLICIT,
            "mutation_implicit", 1, setOf(family), listOf(TConAffixRewards.StatLine("tconstruct:$stat")), emptyList(), listOf(mutationTier))
    }
    private val origins = listOf(AffixOrigin.GLOBAL, AffixOrigin.NETHER, AffixOrigin.AETHER)
    private val definitions get() = TConAffixRewards.affixPool
    private val profiles get() = TConAffixRewards.allPartProfiles.associateBy { it.itemId }
    private const val CASES_PER_TICK = 96
    // Cobalt gives nonzero toughness/knockback on plate armor. Prefer known materials, then use
    // the loaded registry for slots with other stat types (including add-ons).
    private val preferred = listOf("cobalt", "wood", "string", "iron", "leather", "feather")
        .map { "tconstruct:$it" }

    // This is the intended affix-grant contract, not a call back into modifierApplicable().
    // A new modifier grant must explicitly declare its eligibility here.
    private val grantTags = mapOf(
        "tconstruct:autosmelt" to listOf("harvest", "fishing_rods"),
        "tconstruct:exchanging" to listOf("harvest"),
        "tconstruct:severing" to listOf("melee", "ranged/launcher"),
        "tconstruct:sweeping_edge" to listOf("melee/sword"),
        "tconstruct:pierce" to listOf("melee", "ranged/launcher"),
        "tconstruct:fiery" to listOf("melee", "ranged/bows", "fishing_rods", "armor/worn", "shields"),
        "tconstruct:soulspeed" to listOf("armor/boots"),
        "tconstruct:reflecting" to listOf("shields")
    ).mapValues { (_, paths) ->
        paths.map { TagKey.create(Registries.ITEM, ResourceLocation("tconstruct", "modifiable/$it")) }
    }

    private data class Target(
        val name: String, val baseline: ItemStack, val inputs: List<ItemStack>, val stationRecipe: ToolBuildingRecipe?
    ) {
        val station get() = stationRecipe != null
        val partIds = inputs.map { itemId(it) }
        val base = ToolStack.from(baseline)
        // Native grants may themselves change stats. Compare to the same ordinary TCon modifiers
        // installed directly, so the measured difference is only the percentage affixes.
        val controls = mutableMapOf<Map<String, Int>, ItemStack>()
        fun control(grants: Map<String, Int>): ItemStack = if (grants.isEmpty()) baseline else controls.getOrPut(grants) {
            baseline.copy().also { stack ->
                val tool = ToolStack.from(stack)
                grants.forEach { (id, level) -> tool.addModifier(modifierId(id), level) }
            }
        }
    }

    private data class Pick(val slot: Int, val definition: TConAffixRewards.AffixDefinition, val tier: TConAffixRewards.Tier) {
        val seed = 0x5A17L + 31L * slot + definition.id.hashCode() + 997L * tier.rank
        override fun toString() = "${slot + 1}:${definition.id}[${tier.rank}]"
    }

    private class Inputs(private val stacks: List<ItemStack>, private val tool: ItemStack = ItemStack.EMPTY) : ITinkerStationContainer {
        override fun getTinkerableStack(): ItemStack = tool
        override fun getInput(index: Int): ItemStack = stacks.getOrElse(index) { ItemStack.EMPTY }
        override fun getInputCount(): Int = stacks.size
        override fun getInputMaterial(index: Int): MaterialRecipe? = null // Building uses the stamped part itself.
    }

    private class Report {
        var failures = 0
        var cases = 0
        val examples = linkedMapOf<String, String>()
        val counts = sortedMapOf<String, Int>()
        val failingChecks = sortedMapOf<String, Int>()
        val compatibleDefinitions = sortedSetOf<String>()
        val compatibleLines = sortedSetOf<String>()
        val testedMutations = sortedSetOf<String>()
        fun expect(ok: Boolean, target: Target, detail: String, message: () -> String) {
            if (!ok) {
                failures++
                failingChecks.merge(detail, 1, Int::plus)
                if (examples.size < 24 && detail !in examples) examples[detail] = "${target.name}: ${message()}"
            }
        }
    }

    private fun statOracle(): Map<String, FloatToolStat> {
        check(MaterialRegistry.isFullyLoaded() && ModifierManager.INSTANCE.isDynamicModifiersLoaded) {
            "Affix matrix requires loaded TCon material and modifier data"
        }
        definitions.flatMap { it.modifiers }.map { it.id }.distinct().forEach { id ->
            check(id in grantTags && ModifierManager.INSTANCE.contains(modifierId(id))) { "Missing oracle or native modifier: $id" }
        }
        return (definitions + mutations.values).flatMap { it.stats }.map { it.stat }.distinct().associateWith { id ->
            ToolStats.getToolStat(ToolStatId.tryParse(id)!!) as? FloatToolStat ?: error("No numeric affix oracle for $id")
        }
    }

    fun run(helper: GameTestHelper, lane: Lane) {
        val stats = statOracle()
        val targets = targets(helper)
        val player = ServerPlayer(helper.level.server, helper.level, GameProfile(UUID.randomUUID(), "affix-matrix"))
        val report = Report()
        val cases = targets.asSequence().flatMap { target -> picks(target, lane).map { target to it } }.iterator()
        fun step() {
            repeat(CASES_PER_TICK) {
                if (!cases.hasNext()) {
                    val unreachable = definitions.map { it.id }.toSet() - report.compatibleDefinitions
                    if (lane == Lane.LOADOUTS) {
                        stationCraftAndReplacement(helper, player, targets, stats, report)
                        val missing = mutations.values.map { it.id }.toSet() - report.testedMutations
                        helper.assertTrue(missing.isEmpty(), "No matching profiled part for mutation variants: $missing")
                        log.info("Affix matrix mutation variants exercised: {}", report.testedMutations)
                    }
                    log.info("Affix matrix {}: {} cases, {} failures; cases by target: {}; tested part IDs: {}; configured profiles without a tested slot: {}",
                        lane, report.cases, report.failures, report.counts, targets.flatMap { it.partIds }.toSortedSet().intersect(profiles.keys),
                        (profiles.keys - targets.flatMap { it.partIds }.toSet()).sorted())
                    if (lane == Lane.SINGLE_TIERS) {
                        val configuredLines = definitions.flatMap { definition ->
                            definition.stats.map { "${definition.id}/${it.stat}" } +
                                definition.modifiers.map { "${definition.id}/${it.id}" }
                        }.toSet()
                        log.info("Affix matrix effect lines with no compatible target in this fixture: {}",
                            (configuredLines - report.compatibleLines).sorted())
                    }
                    helper.assertTrue(report.cases > 0 && report.counts.keys == targets.map { it.name }.toSet(),
                        "Affix matrix $lane did not exercise every discovered target")
                    helper.assertTrue(lane != Lane.SINGLE_TIERS || unreachable.isEmpty(),
                        "Affix definitions without a compatible target: $unreachable")
                    finish(helper, "Affix matrix $lane", report)
                    return
                }
                val (target, selection) = cases.next()
                verifyCase(player, target, selection, stats, lane == Lane.LOADOUTS, report)
                report.cases++
                report.counts.merge(target.name, 1, Int::plus)
            }
            helper.runAfterDelay(1L) { step() }
        }
        step()
    }

    private fun finish(helper: GameTestHelper, scenario: String, report: Report) {
        helper.assertTrue(report.failures == 0, "$scenario: ${report.failures} assertion failures ${report.failingChecks}. First per check:\n" +
            report.examples.entries.joinToString("\n") { (key, message) -> "$key: $message" })
        helper.succeed()
    }

    private fun assemble(helper: GameTestHelper, recipe: ToolBuildingRecipe, parts: List<ItemStack>): ItemStack {
        val container = Inputs(parts)
        check(recipe.matches(container, helper.level)) { "${recipe.id}: native building recipe rejected fixture parts" }
        val result = recipe.getValidatedResult(container, helper.level.registryAccess())
        check(result.isSuccess) { "${recipe.id}: native recipe rejected the fixture: ${result.message}" }
        return result.result.stack.also { stack ->
            check(ToolStack.isInitialized(stack)) { "${recipe.id}: recipe returned an uninitialized tool" }
        }
    }

    private fun targets(helper: GameTestHelper): List<Target> {
        val profiles = profiles.keys
        val materials = MaterialRegistry.getInstance().visibleMaterials.sortedWith(compareBy<IMaterial> {
            preferred.indexOf(it.identifier.toString()).let { index -> if (index < 0) Int.MAX_VALUE else index }
        }.thenBy { it.identifier.toString() })
        fun partStack(part: IToolPart): ItemStack = part.withMaterial(materials.firstOrNull { part.canUseMaterial(it) }
            ?.identifier ?: error("No valid material for ${ForgeRegistries.ITEMS.getKey(part.asItem())}"))
        val station = helper.level.recipeManager.recipes.filterIsInstance<ToolBuildingRecipe>().sortedBy { it.id.toString() }
            .filter { recipe -> recipe.toolParts.any { ForgeRegistries.ITEMS.getKey(it.asItem()).toString() in profiles } }
            .map { recipe ->
                val inputs = recipe.toolParts.map(::partStack) + recipe.extraRequirements.map { ingredient ->
                    ingredient.items.firstOrNull()?.copy() ?: error("${recipe.id}: extra ingredient has no items")
                }
                Target("station/${recipe.id}", assemble(helper, recipe, inputs), inputs, recipe)
            }
        val stationOutputs = station.map { itemId(it.baseline) }.toSet()
        val sentinels = setOf("pickaxe", "sword", "longbow", "crossbow", "arrow", "plate_boots")
            .map { "tconstruct:$it" }.toSet()
        check(stationOutputs.containsAll(sentinels)) { "Missing required native recipe outputs: ${sentinels - stationOutputs}" }

        // Some tools have profiled parts but no station recipe (e.g. the cast plate shield).
        // Test the affix transfer API with a real initialized native stack, not a fabricated
        // Forge crafting event that would make casting look supported when it isn't tested.
        val direct = ForgeRegistries.ITEMS.values.filterIsInstance<IModifiable>().mapNotNull { tool ->
            val id = ForgeRegistries.ITEMS.getKey(tool.asItem()).toString()
            if (id in stationOutputs || !tool.toolDefinition.isDataLoaded) return@mapNotNull null
            val parts = ToolPartsHook.parts(tool.toolDefinition)
            if (parts.none { ForgeRegistries.ITEMS.getKey(it.asItem()).toString() in profiles }) return@mapNotNull null
            val inputs = parts.map(::partStack)
            val used = mutableSetOf<Int>()
            val variants = ToolMaterialHook.stats(tool.toolDefinition).map { type ->
                val slot = parts.indices.firstOrNull { it !in used && parts[it].statType == type }
                if (slot != null) {
                    used.add(slot)
                    MaterialVariant.of(parts[slot].getMaterial(inputs[slot]))
                } else {
                    val material = materials.firstOrNull {
                        MaterialRegistry.getInstance().getMaterialStats<IMaterialStats>(it.identifier, type).isPresent
                    } ?: error("$id: no material supplies native stat type $type")
                    MaterialVariant.of(material)
                }
            }
            val stack = ToolStack.createTool(tool.asItem(), tool.toolDefinition, MaterialNBT(variants)).createStack()
            check(ToolStack.isInitialized(stack)) { "$id: direct fixture returned an uninitialized tool" }
            Target("direct/$id", stack, inputs, null)
        }.sortedBy { it.name }
        check((station + direct).any { itemId(it.baseline) == "tconstruct:plate_shield" }) { "Missing plate shield target" }
        return station + direct
    }

    private fun picks(target: Target, lane: Lane): Sequence<List<Pick>> = sequence {
        val byPart = profiles
        val slots = target.partIds.map { id -> byPart[id]?.let { profile -> definitions.filter { it.allows(profile.family) } }.orEmpty() }
        fun highestTier(slot: Int, definition: TConAffixRewards.AffixDefinition) =
            Pick(slot, definition, if (definition.stats.isEmpty()) unique else definition.tiers.minBy { it.rank })
        when (lane) {
            Lane.SINGLE_TIERS -> for ((slot, pool) in slots.withIndex()) for (definition in pool) {
                for (tier in if (definition.stats.isEmpty()) listOf(unique) else definition.tiers) yield(listOf(Pick(slot, definition, tier)))
            }
            Lane.PAIRS -> {
                val all = slots.flatMapIndexed { slot, pool -> pool.map { highestTier(slot, it) } }
                for ((i, a) in all.withIndex()) for (j in i + 1 until all.size) {
                    val b = all[j]
                    if (a.slot != b.slot || (a.definition.group != b.definition.group && origins.any { origin ->
                            AffixOrigins.allowsAffix(origin, a.definition.id) && AffixOrigins.allowsAffix(origin, b.definition.id)
                        })) yield(listOf(a, b))
                }
            }
            Lane.LOADOUTS -> for (origin in origins) for (rotation in 0..2) {
                val loadout = slots.flatMapIndexed { slot, pool ->
                    val legal = pool.filter { AffixOrigins.allowsAffix(origin, it.id) }
                    val start = (rotation * 5 + slot) % max(1, legal.size)
                    val rotated = legal.drop(start) + legal.take(start)
                    val used = mutableSetOf<String>()
                    val regular = listOf(AffixKind.PREFIX, AffixKind.SUFFIX).flatMap { kind ->
                        rotated.asSequence().filter { it.kind == kind && used.add(it.group) }.take(3)
                            .map { highestTier(slot, it) }.toList()
                    }
                    if (rotation == 2 && regular.isNotEmpty()) {
                        val family = byPart.getValue(target.partIds[slot]).family
                        regular + Pick(slot, mutations.getValue(family), mutationTier)
                    } else regular
                }
                if (loadout.isNotEmpty()) yield(loadout)
            }
        }
    }

    private data class Effect(val pick: Pick, val stored: CompoundTag, val rolls: List<Pair<String, Double>>,
                              val grants: List<TConAffixRewards.ModifierGrant>)

    private fun ordinaryTag(target: Target, pick: Pick): CompoundTag =
        TConAffixRewards.createAffix(pick.definition, pick.tier, target.partIds[pick.slot], RandomSource.create(pick.seed))

    private fun effects(target: Target, selection: List<Pick>, stats: Map<String, FloatToolStat>): List<Effect> = selection.map { pick ->
        val implicit = pick.definition.kind == AffixKind.IMPLICIT
        val stored = if (implicit) {
            val part = target.inputs[pick.slot].copy()
            val companions = selection.filter { it.slot == pick.slot && it.definition.kind != AffixKind.IMPLICIT }
                .map { ordinaryTag(target, it) }
            TConAffixRewards.writeToolAffixes(part, companions)
            check(AffixCrafting.apply(part, AffixCurrencyType.MUTATE, RandomSource.create(implicitSeed)) == AffixOperationResult.APPLIED) {
                "${target.name} $pick: mutation did not apply"
            }
            val mutated = TConAffixRewards.existingToolAffixes(part)
            check(mutated.size == companions.size + 1 && mutated.dropLast(1) == companions &&
                mutated.last().getString("kind") == AffixKind.IMPLICIT.id) { "${target.name} $pick: did not append a mutation implicit" }
            mutated.last()
        } else ordinaryTag(target, pick)
        val rng = RandomSource.create(if (implicit) implicitSeed else pick.seed)
        if (implicit) rng.nextFloat() // Currency outcome; the next draw is the percentage.
        val rollWidth = if (implicit) 0.10 else pick.tier.maxPercent - pick.tier.minPercent
        val rolls = pick.definition.stats.map { line ->
            line.stat to ((pick.tier.minPercent + rng.nextDouble() * rollWidth) * line.scale)
        }.filter { (id, _) ->
            val stat = stats.getValue(id)
            stat.supports(target.baseline.item) && target.base.stats.get(stat) > 0f
        }
        val grants = pick.definition.modifiers.filter { grant -> grantTags.getValue(grant.id).any { target.baseline.`is`(it) } }
        Effect(pick, stored, rolls, grants)
    }

    private fun affixedInputs(target: Target, effects: List<Effect>): List<ItemStack> {
        val bySlot = effects.groupBy { it.pick.slot }
        return target.inputs.mapIndexed { slot, base ->
            base.copy().also { stack -> bySlot[slot]?.let { TConAffixRewards.writeToolAffixes(stack, it.map { it.stored }) } }
        }
    }

    private fun apply(player: ServerPlayer, target: Target, stack: ItemStack, effects: List<Effect>) {
        val inputs = affixedInputs(target, effects)
        if (target.station) ForgeEventFactory.firePlayerCraftingEvent(player, stack, Inputs(inputs))
        else TConAffixRewards.transferAffixes(stack, inputs)
    }

    private fun verifyCase(player: ServerPlayer, target: Target, selection: List<Pick>, stats: Map<String, FloatToolStat>,
                           lifecycle: Boolean, report: Report) {
        val effects = effects(target, selection, stats)
        selection.filter { it.definition.kind == AffixKind.IMPLICIT }.forEach { report.testedMutations += it.definition.id }
        val stack = target.baseline.copy()
        apply(player, target, stack, effects)
        assertEffects(target, stack, effects, stats, report, "assembly")
        if (!lifecycle) return
        val restored = ItemStack.of(stack.save(CompoundTag()))
        assertEffects(target, restored, effects, stats, report, "reload")
        ToolStack.from(restored).rebuildStats()
        assertEffects(target, restored, effects, stats, report, "rebuild")
        apply(player, target, restored, effects)
        assertEffects(target, restored, effects, stats, report, "replay")
        if (effects.any { effect -> effect.rolls.any { it.first == "tconstruct:attack_speed" } }) {
            val tool = ToolStack.from(restored)
            tool.setDamage(tool.stats.getInt(ToolStats.DURABILITY))
            val brokenControl = target.baseline.copy()
            ToolStack.from(brokenControl).let { it.setDamage(it.stats.getInt(ToolStats.DURABILITY)) }
            report.expect(ToolStack.from(restored).isBroken &&
                attackSpeed(restored, EquipmentSlot.MAINHAND) == attackSpeed(brokenControl, EquipmentSlot.MAINHAND),
                target, "broken attack speed") { "$selection changed the broken mainhand attack speed" }
            tool.setDamage(0)
            assertEffects(target, restored, effects, stats, report, "repair")
        }
    }

    private fun assertEffects(target: Target, stack: ItemStack, effects: List<Effect>, stats: Map<String, FloatToolStat>,
                              report: Report, phase: String, ordinary: Map<String, Int> = emptyMap()) {
        val expected = effects.sortedBy { it.pick.slot }.filter { it.rolls.isNotEmpty() || it.grants.isNotEmpty() }
        val tagProjection = expected.map { effect -> listOf(effect.pick.definition.id, effect.pick.tier.rank,
            effect.pick.definition.kind.id, effect.pick.definition.group, target.partIds[effect.pick.slot], effect.rolls, effect.grants) }
        val actual = TConAffixRewards.existingToolAffixes(stack).map { tag -> listOf(tag.getString("id"), tag.getInt("tier"),
            tag.getString("kind"), tag.getString("group"), tag.getString("source_part"), TConAffixRewards.rolls(tag),
            TConAffixRewards.grantedModifiers(tag)) }
        val picks = effects.map { it.pick }
        // Source replacements may reorder the flat payload. Do not hide missed or duplicated
        // same-type parts by comparing sets: require each full entry with its multiplicity.
        report.expect(actual.groupingBy { it }.eachCount() == tagProjection.groupingBy { it }.eachCount(),
            target, "$phase payload") { "$picks expected $tagProjection, got $actual" }
        expected.forEach { effect ->
            val definition = effect.pick.definition.id
            report.compatibleDefinitions += definition
            effect.rolls.forEach { report.compatibleLines += "$definition/${it.first}" }
            effect.grants.forEach { report.compatibleLines += "$definition/${it.id}" }
        }
        val tool = ToolStack.from(stack)
        report.expect(stack.item == target.baseline.item && stack.count == target.baseline.count && tool.materials == target.base.materials,
            target, "$phase item/count/materials") { "$picks changed the item, count or part materials" }
        val factors = expected.flatMap { it.rolls }.groupBy({ it.first }, { it.second })
            .mapValues { (_, rolls) -> rolls.fold(1.0) { total, roll -> total * (1.0 + roll) } }
        val owned = expected.flatMap { it.grants }.groupBy { it.id }.mapValues { (_, grants) -> grants.sumOf { it.level } }
        val totals = (ordinary.keys + owned.keys).associateWith { (ordinary[it] ?: 0) + (owned[it] ?: 0) }
        val control = target.control(totals)
        val base = ToolStack.from(control)
        val ledger = tool.persistentData.getCompound(AffixModifiers.MULTIPLIERS_KEY)
        report.expect(ledger.allKeys == factors.keys && factors.all { (id, factor) -> close(ledger.getFloat(id).toDouble(), factor) },
            target, "$phase percentage ledger") { "$picks expected $factors, got $ledger" }
        report.expect(TConAffixRewards.ownedModifierLevels(tool) == owned, target, "$phase owned grants") {
            "$picks expected $owned, got ${TConAffixRewards.ownedModifierLevels(tool)}"
        }
        val driver = AffixModifiers.STAT_DRIVER.id
        val driverLevel = if (factors.isEmpty()) 0 else 1
        val upgrades = tool.getUpgrades().associate { it.id to it.level }
        val expectedUpgrades = base.getUpgrades().associate { it.id to it.level }.toMutableMap()
        if (driverLevel > 0) expectedUpgrades[driver] = driverLevel
        report.expect(upgrades == expectedUpgrades && tool.modifiers.getLevel(driver) == driverLevel,
            target, "$phase upgrades") { "$picks expected $expectedUpgrades, got $upgrades" }
        grantTags.keys.forEach { id ->
            val mod = modifierId(id)
            report.expect(tool.modifiers.getLevel(mod) == base.modifiers.getLevel(mod), target, "$phase active $id") {
                "$picks expected level ${base.modifiers.getLevel(mod)}, got ${tool.modifiers.getLevel(mod)}"
            }
        }
        stats.forEach { (id, stat) ->
            val factor = factors[id] ?: 1.0
            val before = base.stats.get(stat).toDouble()
            val wanted = if (stat == ToolStats.ATTACK_SPEED) before else before * factor
            val found = tool.stats.get(stat).toDouble()
            report.expect(close(found, wanted), target, "$phase native $id") { "$picks baseline $before × $factor: expected $wanted, got $found" }
        }
        if (control.maxDamage > 0) {
            val durability = (base.stats.get(ToolStats.DURABILITY) * (factors["tconstruct:durability"] ?: 1.0)).toInt()
            // Native stats are float; tolerating a one-point boundary here does not relax the float assertion above.
            report.expect(abs(stack.maxDamage.toLong() - durability) <= 1, target, "$phase maximum damage") {
                "$picks expected maximum damage $durability, got ${stack.maxDamage}"
            }
        }
        val speedFactor = factors["tconstruct:attack_speed"] ?: 1.0
        val main = attackSpeed(stack, EquipmentSlot.MAINHAND)
        val baselineMain = attackSpeed(control, EquipmentSlot.MAINHAND)
        val added = main.filterKeys { it !in baselineMain }.values
        val wantedBonus = base.stats.get(ToolStats.ATTACK_SPEED) * (speedFactor - 1.0)
        val correctBonus = if (wantedBonus == 0.0) added.isEmpty() else
            added.size == 1 && added.single().first == AttributeModifier.Operation.ADDITION && close(added.single().second, wantedBonus)
        report.expect(main.filterKeys { it in baselineMain } == baselineMain && correctBonus,
            target, "$phase mainhand attack speed") { "$picks expected added attack speed $wantedBonus, got $added" }
        report.expect(attackSpeed(stack, EquipmentSlot.OFFHAND) == attackSpeed(control, EquipmentSlot.OFFHAND),
            target, "$phase offhand attack speed") { "$picks changed offhand attack speed" }
    }

    /** Drive the real anvil swap recipe. The oracle models which physical slots are occupied,
     * and builds fresh controls from those parts, never from the previously swapped tool. */
    fun runReparting(helper: GameTestHelper) {
        val stats = statOracle()
        val targets = targets(helper)
        val recipes = helper.level.recipeManager.recipes.filterIsInstance<TinkerStationPartSwapping>()
        check(recipes.isNotEmpty()) { "No native Tinker Station part-swap recipes loaded" }
        val materials = MaterialRegistry.getInstance().visibleMaterials.sortedBy { it.identifier.toString() }
        val player = ServerPlayer(helper.level.server, helper.level, GameProfile(UUID.randomUUID(), "affix-repart"))
        helper.setBlock(BlockPos.ZERO, TinkerTables.tinkersAnvil.get())
        val anvil = helper.getBlockEntity(BlockPos.ZERO) as TinkerStationBlockEntity
        val report = Report()
        val skipped = sortedSetOf<String>()
        val repeatedSlots = sortedSetOf<String>()
        val coveredItems = sortedSetOf<String>()
        val pending = targets.iterator()
        fun step() {
            if (!pending.hasNext()) {
                log.info("Affix reparting: {} committed swaps; swaps by target: {}; duplicate-part targets: {}; no native swap case: {}",
                    report.cases, report.counts, repeatedSlots, skipped)
                helper.assertTrue("tconstruct:pickaxe" in coveredItems, "Did not commit real pickaxe swaps")
                helper.assertTrue("tconstruct:longbow" in repeatedSlots, "Did not swap both same-type limb slots on the longbow")
                verifyDormantStat(helper, player, anvil, targets, stats, report)
                finish(helper, "Repeated Tinker Station part swaps", report)
                return
            }
            val target = pending.next()
            val slots = swapParts(helper, target, anvil, materials, recipes)
            if (slots.isEmpty()) skipped += target.name else {
                val output = itemId(target.baseline)
                coveredItems += output
                if (slots.keys.map { target.partIds[it] }.toSet().size < slots.size) repeatedSlots += output
                verifyReparting(helper, player, anvil, target, slots, stats, report)
            }
            helper.runAfterDelay(1L) { step() }
        }
        step()
    }

    private fun swapParts(helper: GameTestHelper, target: Target, anvil: TinkerStationBlockEntity,
                          materials: List<IMaterial>, recipes: List<TinkerStationPartSwapping>): Map<Int, ItemStack> {
        if (!target.station || target.inputs.size > anvil.inputCount) return emptyMap()
        val parts = ToolPartsHook.parts(target.base.definition)
        val profiledParts = profiles
        return buildMap {
            for ((slot, part) in parts.withIndex()) {
                val original = target.inputs.getOrNull(slot) ?: continue
                if (part.asItem() != original.item || itemId(original) !in profiledParts || slot >= anvil.inputCount) continue
                val initial = part.getMaterial(original)
                val alternate = materials.firstOrNull { it.identifier != initial && part.canUseMaterial(it) }
                    ?.let { part.withMaterial(it.identifier) } ?: continue
                val input = Inputs(List(anvil.inputCount) { if (it == slot) alternate else ItemStack.EMPTY }, target.baseline)
                if (recipes.any { it.matches(input, helper.level) }) put(slot, alternate)
            }
        }
    }

    private fun swapPick(target: Target, slot: Int, variant: Int, stats: Map<String, FloatToolStat>): Pick {
        val family = profiles.getValue(target.partIds[slot]).family
        val candidates = definitions.filter { it.allows(family) }.map { definition ->
            val tier = if (definition.stats.isEmpty()) unique else definition.tiers.minBy { it.rank }
            Pick(slot, definition, tier)
        }
        // Deliberately overlap a regular upgrade and an affix-owned grant, then remove the latter.
        if (variant == 0 && itemId(target.baseline) == "tconstruct:pickaxe" && target.partIds[slot] == "tconstruct:tool_binding") {
            return candidates.single { it.definition.id == "waycleaver" }
        }
        val compatible = candidates.filter { pick ->
            val effect = effects(target, listOf(pick), stats).single()
            effect.rolls.isNotEmpty() || effect.grants.isNotEmpty()
        }.ifEmpty { candidates }
        return compatible[(slot + variant) % compatible.size]
    }

    private fun verifyReparting(helper: GameTestHelper, player: ServerPlayer, anvil: TinkerStationBlockEntity,
                                target: Target, alternates: Map<Int, ItemStack>, stats: Map<String, FloatToolStat>, report: Report) {
        val recipe = checkNotNull(target.stationRecipe)
        val ordinary = if (itemId(target.baseline) == "tconstruct:pickaxe") mapOf("tconstruct:exchanging" to 1) else emptyMap()
        val currentParts = target.inputs.toMutableList()
        val currentPicks = alternates.keys.associateWith { swapPick(target, it, 0, stats) }.toMutableMap()
        val startingEffects = effects(target, currentPicks.values.toList(), stats)
        var actual = target.control(ordinary).copy()
        apply(player, target, actual, startingEffects)
        assertEffects(target, actual, startingEffects, stats, report, "original build", ordinary)

        for ((round, label) in listOf("replace with affixed", "replace with plain", "reapply affixes").withIndex()) {
            val slots = alternates.keys.toList().let { if (round % 2 == 0) it else it.reversed() }
            for (slot in slots) {
                currentParts[slot] = if (round == 1) target.inputs[slot] else alternates.getValue(slot)
                val reference = target.copy(baseline = assemble(helper, recipe, currentParts), inputs = currentParts.toList())
                if (round == 1) currentPicks.remove(slot) else currentPicks[slot] = swapPick(reference, slot, round + 1, stats)
                val expected = effects(reference, currentPicks.values.sortedBy { it.slot }, stats)
                val replacement = affixedInputs(reference, expected)[slot]
                actual = commitSwap(player, anvil, actual, replacement, slot, report, target, "$label slot ${slot + 1}")
                assertEffects(reference, actual, expected, stats, report, label, ordinary)
                compareWithFresh(player, reference, actual, expected, ordinary, report, label)
                report.cases++
                report.counts.merge(target.name, 1, Int::plus)
            }
            actual = ItemStack.of(actual.save(CompoundTag()))
            ToolStack.from(actual).rebuildStats()
        }
        val reference = target.copy(baseline = assemble(helper, recipe, currentParts), inputs = currentParts.toList())
        val expected = effects(reference, currentPicks.values.sortedBy { it.slot }, stats)
        assertEffects(reference, actual, expected, stats, report, "final save/rebuild", ordinary)
        compareWithFresh(player, reference, actual, expected, ordinary, report, "final save/rebuild")
    }

    private fun verifyDormantStat(helper: GameTestHelper, player: ServerPlayer, anvil: TinkerStationBlockEntity,
                                  targets: List<Target>, stats: Map<String, FloatToolStat>, report: Report) {
        val target = targets.first { it.station && itemId(it.baseline) == "tconstruct:plate_boots" }
        val recipe = checkNotNull(target.stationRecipe)
        val plateSlot = target.partIds.indexOf("tconstruct:boots_plating")
        val mailleSlot = target.partIds.indexOf("tconstruct:maille")
        check(plateSlot >= 0 && mailleSlot >= 0) { "Dormant stat fixture needs plate boots with plating and maille" }
        val plate = target.inputs[plateSlot].item as IToolPart
        fun withPlating(material: String): Target {
            val input = plate.withMaterial(MaterialId("tconstruct", material))
            val parts = target.inputs.toMutableList().also { it[plateSlot] = input }
            return target.copy(baseline = assemble(helper, recipe, parts), inputs = parts)
        }
        val iron = withPlating("iron")
        val cobalt = withPlating("cobalt")
        val definition = definitions.single { it.id == "of_bound_plates" }
        val picks = listOf(Pick(mailleSlot, definition, definition.tiers.first()))
        val dormant = effects(iron, picks, stats)
        val active = effects(cobalt, picks, stats)
        check(dormant.single().rolls.map { it.first } == listOf("tconstruct:armor") && active.single().rolls.size == 2) {
            "Plating fixtures must toggle only the knockback component of Bound Plates"
        }
        val tool = iron.baseline.copy()
        apply(player, iron, tool, dormant)
        assertEffects(iron, tool, dormant, stats, report, "dormant hybrid")
        val restored = ItemStack.of(tool.save(CompoundTag()))
        val reactivated = commitSwap(player, anvil, restored, cobalt.inputs[plateSlot].copy(), plateSlot, report, cobalt, "activate hybrid")
        assertEffects(cobalt, reactivated, active, stats, report, "activated hybrid from untouched part")
        val again = commitSwap(player, anvil, reactivated, iron.inputs[plateSlot].copy(), plateSlot, report, iron, "deactivate hybrid")
        assertEffects(iron, again, dormant, stats, report, "deactivated hybrid from untouched part")
    }

    private fun commitSwap(player: ServerPlayer, anvil: TinkerStationBlockEntity, original: ItemStack,
                           replacement: ItemStack, slot: Int, report: Report, target: Target, label: String): ItemStack {
        val inputSlot = TinkerStationBlockEntity.INPUT_SLOT + slot
        anvil.setItem(TinkerStationBlockEntity.TINKER_SLOT, original)
        anvil.setItem(inputSlot, replacement)
        val result = anvil.calcResult(player).copy()
        check(!result.isEmpty && anvil.lastRecipe is TinkerStationPartSwapping) {
            "${target.name} $label: native swap did not produce a result (${anvil.currentError})"
        }
        anvil.craftingResult.craftResult(player, result, result.count)
        report.expect(anvil.getItem(TinkerStationBlockEntity.TINKER_SLOT).isEmpty && anvil.getItem(inputSlot).isEmpty,
            target, "$label input consumption") { "Native swap did not consume the original tool and replacement part" }
        // Keep cases independent where the native transaction is already known to have failed.
        anvil.setItem(TinkerStationBlockEntity.TINKER_SLOT, ItemStack.EMPTY)
        anvil.setItem(inputSlot, ItemStack.EMPTY)
        return result
    }

    private fun compareWithFresh(player: ServerPlayer, reference: Target, actual: ItemStack, expected: List<Effect>,
                                 ordinary: Map<String, Int>, report: Report, label: String) {
        val fresh = reference.control(ordinary).copy()
        apply(player, reference, fresh, expected)
        val swapped = ToolStack.from(actual)
        val rebuilt = ToolStack.from(fresh)
        report.expect(swapped.stats == rebuilt.stats && swapped.multipliers == rebuilt.multipliers &&
            actual.maxDamage == fresh.maxDamage && attackSpeed(actual, EquipmentSlot.MAINHAND) == attackSpeed(fresh, EquipmentSlot.MAINHAND),
            reference, "$label differs from fresh build") {
            "${expected.map { it.pick }}; swapped stats ${swapped.stats}, fresh stats ${rebuilt.stats}; " +
                "swapped multipliers ${swapped.multipliers}, fresh multipliers ${rebuilt.multipliers}"
        }
    }

    private fun stationCraftAndReplacement(helper: GameTestHelper, player: ServerPlayer, targets: List<Target>,
                                           stats: Map<String, FloatToolStat>, report: Report) {
        val target = targets.first { it.station && itemId(it.baseline) == "tconstruct:pickaxe" &&
            "tconstruct:tool_binding" in it.partIds && "tconstruct:pick_head" in it.partIds }
        fun pick(part: String, id: String): Pick {
            val def = definitions.single { it.id == id }
            return Pick(target.partIds.indexOf("tconstruct:$part"), def, if (def.stats.isEmpty()) unique else def.tiers.first())
        }
        val old = effects(target, listOf(pick("pick_head", "vital_temper"), pick("tool_binding", "waycleaver"),
            pick("tool_binding", "patient_core"), pick("tool_binding", "delvers_cut")), stats)
        val replacementPick = pick("tool_binding", "laminated_guard")
        // Exercise the actual server station commit once. The broad matrix uses the same Forge
        // event without placing thousands of stations or needing a client menu.
        helper.setBlock(BlockPos.ZERO, TinkerTables.tinkerStation.get())
        val station = helper.getBlockEntity(BlockPos.ZERO) as TinkerStationBlockEntity
        affixedInputs(target, old).forEachIndexed { slot, input -> station.setItem(TinkerStationBlockEntity.INPUT_SLOT + slot, input) }
        val stack = station.calcResult(player).copy()
        check(stack.item == target.baseline.item) { "Tinker Station did not produce the expected pickaxe" }
        assertEffects(target, stack, old, stats, report, "station result before pickup")
        val speed = ToolStats.MINING_SPEED
        val panelRow = speed.formatValue(checkNotNull(station.result).tool.stats.get(speed))
        station.craftingResult.craftResult(player, stack, stack.count)
        report.expect(panelRow == speed.formatValue(ToolStack.from(stack).stats.get(speed)), target,
            "station mining speed display") { "Panel: ${panelRow.string}; taken tool: ${speed.formatValue(ToolStack.from(stack).stats.get(speed)).string}" }
        report.expect(target.inputs.indices.all { station.getItem(TinkerStationBlockEntity.INPUT_SLOT + it).isEmpty },
            target, "station consumes parts") { "Station did not consume the pickaxe parts" }
        assertEffects(target, stack, old, stats, report, "station commit")

        val ordinary = mapOf("tconstruct:exchanging" to 1)
        ToolStack.from(stack).addModifier(modifierId("tconstruct:exchanging"), 1)
        assertEffects(target, stack, old, stats, report, "before replacement", ordinary)
        val restored = ItemStack.of(stack.save(CompoundTag()))
        val slot = replacementPick.slot
        val materialPart = target.inputs[slot].item as IToolPart
        val alternative = MaterialRegistry.getInstance().visibleMaterials.sortedBy { it.identifier.toString() }.first {
            it.identifier != materialPart.getMaterial(target.inputs[slot]) && materialPart.canUseMaterial(it)
        }
        val parts = target.inputs.toMutableList().also { it[slot] = materialPart.withMaterial(alternative.identifier) }
        val reference = target.copy(baseline = assemble(helper, checkNotNull(target.stationRecipe), parts), inputs = parts)
        val incoming = effects(reference, listOf(replacementPick), stats)
        val swapped = commitSwap(player, station, restored, affixedInputs(reference, incoming)[slot], slot, report, target, "incompatible swap")
        val survivors = old.filter { it.pick.slot != slot } + incoming
        assertEffects(reference, swapped, survivors, stats, report, "after incompatible replacement", ordinary)
        val head = pick("pick_head", "delvers_cut")
        report.expect(TConAffixRewards.existingToolAffixes(swapped).singleOrNull()?.let {
            it.contains(TConAffixRewards.SOURCE_SLOT) && it.getInt(TConAffixRewards.SOURCE_SLOT) == head.slot
        } == true, target, "unchanged slot identity") { "The unchanged pick head lost its slot ID" }

        // A same-material native repair consumes a part without changing the built part slot.
        ToolStack.from(swapped).setDamage(5)
        val repair = affixedInputs(reference, effects(reference, listOf(head), stats))[head.slot]
        val repaired = commitSwap(player, station, swapped, repair, head.slot, report, reference, "same-material repair")
        report.expect(ToolStack.from(repaired).damage < 5, reference, "same-material repair heals") { "Repair did not restore durability" }
        assertEffects(reference, repaired, survivors, stats, report, "same-material repair preserves affixes", ordinary)
    }

    private fun attackSpeed(stack: ItemStack, slot: EquipmentSlot) =
        stack.getAttributeModifiers(slot).get(ATTACK_SPEED).associate { it.id to (it.operation to it.amount) }
    private fun close(actual: Double, expected: Double) = abs(actual - expected) <= 0.00001 * max(1.0, abs(expected))
    private fun itemId(stack: ItemStack) = ForgeRegistries.ITEMS.getKey(stack.item).toString()
    private fun modifierId(id: String) = ModifierId.tryParse(id) ?: error("Bad modifier ID $id")
}
