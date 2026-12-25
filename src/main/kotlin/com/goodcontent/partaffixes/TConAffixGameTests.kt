package com.goodcontent.partaffixes

import com.mojang.authlib.GameProfile
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.RandomSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import slimeknights.tconstruct.library.materials.definition.IMaterial
import slimeknights.tconstruct.library.materials.definition.MaterialId
import slimeknights.tconstruct.library.materials.definition.MaterialVariant
import slimeknights.tconstruct.library.materials.MaterialRegistry
import slimeknights.mantle.client.TooltipKey
import slimeknights.tconstruct.library.modifiers.ModifierHooks
import slimeknights.tconstruct.library.tools.item.IModifiable
import slimeknights.tconstruct.library.tools.nbt.MaterialNBT
import slimeknights.tconstruct.library.tools.nbt.ToolStack
import slimeknights.tconstruct.library.tools.part.ToolPartItem
import slimeknights.tconstruct.library.tools.stat.ToolStats
import java.util.UUID

@GameTestHolder(TConAffixesMod.MOD_ID)
@PrefixGameTestTemplate(false)
object TConAffixGameTests {
    private fun checkFieldMaintenance(helper: GameTestHelper, head: ToolPartItem, affix: CompoundTag) {
        val level = helper.level
        val rng = RandomSource.create(312L)
        val pick = FieldLoot.tool(rng, "tconstruct:pickaxe")
        helper.assertTrue(!pick.isEmpty && pick.damageValue * 10 >= pick.maxDamage && pick.damageValue * 5 <= pick.maxDamage,
            "Field pickaxe must have 80–90% durability")
        val player = testPlayer(helper, "field-grid")
        // A detached recipe grid must not broadcast previews to the fixture's unconnected player.
        val menu = net.minecraft.world.inventory.ChestMenu.threeRows(1, player.inventory)
        val grid = net.minecraft.world.inventory.TransientCraftingContainer(menu, 2, 2)
        val recipe = level.recipeManager.byKey(net.minecraft.resources.ResourceLocation("part_affixes:field_maintenance")).orElseThrow() as FieldMaintenance
        fun craft(base: ItemStack, input: ItemStack): ItemStack {
            val original = base.copy()
            val ingredient = input.copy()
            grid.setItem(0, base)
            grid.setItem(3, input)
            helper.assertTrue(recipe.matches(grid, level), "No maintenance match: $base + $input")
            val result = recipe.assemble(grid, level.registryAccess())
            helper.assertTrue(!result.isEmpty && ItemStack.matches(original, base) && ItemStack.matches(ingredient, input), "Destructive crafting preview")
            helper.assertTrue(recipe.getRemainingItems(grid).all { it.isEmpty }, "Replacement returned an item")
            return result
        }
        val same = head.withMaterial(ToolStack.from(pick).getMaterial(0).variant)
        TConAffixRewards.writeToolAffixes(same, listOf(affix))
        val upgraded = craft(pick, same)
        helper.assertTrue(TConAffixRewards.existingToolAffixes(upgraded).size == 1 && upgraded.damageValue == pick.damageValue,
            "Identical material did not replace affixes while preserving wear")
        val copper = MaterialId("tconstruct", "copper")
        val changed = craft(upgraded, head.withMaterial(copper))
        helper.assertTrue(TConAffixRewards.existingToolAffixes(changed).isEmpty() && changed.damageValue > 0,
            "Material swap kept old affixes or erased wear")
        val repaired = craft(changed, ItemStack(net.minecraft.world.item.Items.COPPER_INGOT, 4))
        helper.assertTrue(repaired.damageValue < changed.damageValue, "Matching ingot did not repair tool")
        grid.setItem(3, ItemStack(net.minecraft.world.item.Items.DIRT))
        helper.assertTrue(!recipe.matches(grid, level), "Unrelated repair material accepted")

        val sword = FieldLoot.tool(rng, "tconstruct:sword")
        val handle = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
            net.minecraft.resources.ResourceLocation("tconstruct:tool_handle")) as ToolPartItem
        val replacement = handle.withMaterial(copper)
        TConAffixRewards.writeToolAffixes(replacement, listOf(affix.copy()))
        for ((position, slot) in listOf(0 to 1, 1 to 2)) {
            grid.setItem(3, ItemStack.EMPTY)
            grid.setItem(position, replacement)
            grid.setItem(1 - position, sword)
            val swapped = recipe.assemble(grid, level.registryAccess())
            helper.assertTrue(!swapped.isEmpty && ToolStack.from(swapped).getMaterial(slot).sameVariant(copper),
                "Wrong duplicate handle selected for column $position")
            helper.assertTrue(TConAffixRewards.existingToolAffixes(swapped).single().getInt(TConAffixRewards.SOURCE_SLOT) == slot,
                "Handle affix was attached to the wrong slot")
        }
        grid.setItem(1, ItemStack.EMPTY)
        grid.setItem(2, replacement)
        helper.assertTrue(!recipe.matches(grid, level), "Ambiguous vertical handle replacement accepted")
        var wildcards = 0
        repeat(100) { seed ->
            val themed = RandomSource.create(seed.toLong()).nextInt(100) >= 5
            val part = FieldLoot.part(RandomSource.create(seed.toLong()), "tconstruct:pickaxe")
            val id = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(part.item).toString()
            helper.assertTrue(TConAffixRewards.existingToolAffixes(part).isNotEmpty(), "Chest part lacks affixes")
            if (themed) helper.assertTrue(id in TConAffixRewards.partLayout(pick), "Unrelated themed part: $id")
            else if (id !in TConAffixRewards.partLayout(pick)) wildcards++
        }
        helper.assertTrue(wildcards > 0, "Wildcard draws never left the pickaxe pool")
    }

    class MutationProbe {
        val events = mutableListOf<com.goodcontent.partaffixes.api.event.RuinousFluxEvent>()
        @net.minecraftforge.eventbus.api.SubscribeEvent fun resolved(event: com.goodcontent.partaffixes.api.event.RuinousFluxEvent) { events += event }
    }
    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic fun committedMutationEmitsOnceAfterCurrencyConsumption(helper: GameTestHelper) {
        val player = testPlayer(helper, "mutation-evidence")
        val target = TConAffixRewards.rollAffixedPart(RandomSource.create(881L), AffixOrigin.GLOBAL, "gametest")!!
        val currency = AffixItems.stack(AffixCurrencyType.MUTATE, 2)
        player.inventory.setItem(0,currency); player.inventory.setItem(1,target)
        val packet = AffixInventoryActionPacket(player.containerMenu.containerId,0,1,AffixCurrencyType.MUTATE.name,AffixNetwork.fingerprint(target),500L)
        val probe=MutationProbe();net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(probe)
        try {
            AffixNetwork.handle(packet.copy(targetFingerprint=packet.targetFingerprint+1,nonce=499L),player)
            helper.assertTrue(probe.events.isEmpty()&&currency.count==2,"Rejected mutation emitted evidence")
            AffixNetwork.handle(packet,player)
            helper.assertTrue(probe.events.size==1&&currency.count==1,"Committed mutation must emit once after currency consumption")
            helper.assertTrue(probe.events.single().destroyed==target.isEmpty,"Evidence misreported destruction")
            AffixNetwork.handle(packet,player)
            helper.assertTrue(probe.events.size==1&&currency.count==1,"Replay emitted another mutation")
        } finally { net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(probe) }
        helper.succeed()
    }
    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 40)
    @JvmStatic
    fun cacheUseProducesOneStampedPartAndConsumesOneCache(helper: GameTestHelper) {
        val player = testPlayer(helper, "cache-main-hand")
        val cache = ItemStack(AffixItems.CACHE.get(), 2)
        player.setItemInHand(InteractionHand.MAIN_HAND, cache)

        cache.use(helper.level, player, InteractionHand.MAIN_HAND)

        helper.assertTrue(cache.count == 1, "A successful cache use must consume exactly one cache")
        val rewards = inventoryParts(player)
        helper.assertTrue(rewards.size == 1, "A successful cache use must insert exactly one Tinkers part")
        assertStampedReward(helper, rewards.single(), AffixOrigin.GLOBAL)
        val original = rewards.single()
        val restored = ItemStack.of(original.save(CompoundTag()))
        helper.assertTrue(restored.item == original.item && restored.count == original.count,
            "Saved cache reward changed item or count")
        helper.assertTrue((restored.item as ToolPartItem).getMaterial(restored) ==
            (original.item as ToolPartItem).getMaterial(original), "Saved cache reward changed material")
        helper.assertTrue(TConAffixRewards.existingToolAffixes(restored) == TConAffixRewards.existingToolAffixes(original),
            "Saved cache reward lost affixes")
        helper.assertTrue(restored.tag == original.tag, "Saved cache reward changed origin or affix metadata")
        assertStampedReward(helper, restored, AffixOrigin.GLOBAL)
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 40)
    @JvmStatic
    fun cacheSupportsOffhandUse(helper: GameTestHelper) {
        val player = testPlayer(helper, "cache-offhand")
        val cache = ItemStack(AffixItems.CACHE.get(), 2)
        player.setItemInHand(InteractionHand.OFF_HAND, cache)

        cache.use(helper.level, player, InteractionHand.OFF_HAND)

        helper.assertTrue(cache.count == 1, "Offhand cache use must consume exactly one cache")
        val rewards = inventoryParts(player)
        helper.assertTrue(rewards.size == 1, "Offhand cache use must insert exactly one Tinkers part")
        assertStampedReward(helper, rewards.single(), AffixOrigin.GLOBAL)
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun everyOriginProducesValidRewardsAcrossDeterministicSamples(helper: GameTestHelper) {
        val origins = listOf(AffixOrigin.GLOBAL, AffixOrigin.NETHER, AffixOrigin.AETHER)
        origins.forEachIndexed { originIndex, origin ->
            repeat(250) { sample ->
                val reward = TConAffixRewards.rollAffixedPart(
                    RandomSource.create(originIndex * 100_000L + sample),
                    origin,
                    "gametest"
                )
                helper.assertTrue(reward != null, "Origin ${origin.id} returned no reward for deterministic sample $sample")
                assertStampedReward(helper, reward!!, origin, "gametest")
            }
        }
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun everySelectableProfileHasAPositiveCompatibleMaterialTier(helper: GameTestHelper) {
        val origins = listOf(AffixOrigin.GLOBAL, AffixOrigin.NETHER, AffixOrigin.AETHER)
        origins.forEach { origin ->
            val modes = if (origin == AffixOrigin.GLOBAL) listOf(false) else listOf(false, true)
            modes.forEach { exclusive ->
                TConAffixRewards.allPartProfiles
                    .filter { AffixOrigins.allowsPart(origin, it.itemId, exclusive) }
                    .forEach { profile ->
                        val item = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
                            net.minecraft.resources.ResourceLocation(profile.itemId)
                        ) as? ToolPartItem
                        if (item != null) {
                            val materials = TConAffixRewards.viableMaterialsByTier(item, origin)
                            helper.assertTrue(
                                TConAffixRewards.hasPositiveWeightedMaterials(materials, origin),
                                "${origin.id}/${if (exclusive) "exclusive" else "themed"}/${profile.itemId} has no positive compatible tier"
                            )
                        }
                    }
            }
        }
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun inventoryPacketsAreAtomicAndReplaySafe(helper: GameTestHelper) {
        val player = testPlayer(helper, "affix-packet")
        val target = TConAffixRewards.rollAffixedPart(RandomSource.create(781L), AffixOrigin.GLOBAL, "gametest")
        helper.assertTrue(target != null, "Could not create packet target")
        val oneAffix = TConAffixRewards.existingToolAffixes(target!!).take(1)
        TConAffixRewards.writeToolAffixes(target, oneAffix)
        val source = AffixItems.stack(AffixCurrencyType.REMOVE, 2)
        player.inventory.setItem(0, source)
        player.inventory.setItem(1, target)

        val targetFingerprint = AffixNetwork.fingerprint(target)
        val differentCount = target.copy().apply { count += 1 }
        val differentTag = target.copy().apply { orCreateTag.putString("fingerprint_test", "changed") }
        helper.assertTrue(targetFingerprint != AffixNetwork.fingerprint(differentCount), "Fingerprint must include stack count")
        helper.assertTrue(targetFingerprint != AffixNetwork.fingerprint(differentTag), "Fingerprint must include stack NBT")
        helper.assertTrue(targetFingerprint == AffixNetwork.fingerprint(target.copy()), "Fingerprint must be stable for an exact copy")

        val valid = AffixInventoryActionPacket(
            player.containerMenu.containerId,
            0,
            1,
            AffixCurrencyType.REMOVE.name,
            targetFingerprint,
            10L
        )
        AffixNetwork.handle(valid, player)
        helper.assertTrue(source.count == 1, "Applied packet did not consume exactly one currency")
        helper.assertTrue(TConAffixRewards.existingToolAffixes(target).isEmpty(), "Applied remove packet did not remove the affix")

        AffixNetwork.handle(valid, player)
        helper.assertTrue(source.count == 1, "Replayed packet consumed currency a second time")

        val staleFingerprint = valid.copy(
            currencyType = AffixCurrencyType.RECAST.name,
            targetFingerprint = valid.targetFingerprint + 1,
            nonce = 11L
        )
        AffixNetwork.handle(staleFingerprint, player)
        helper.assertTrue(source.count == 1, "Stale-target packet consumed currency")
        helper.assertTrue(TConAffixRewards.existingToolAffixes(target).isEmpty(), "Stale-target packet mutated its target")
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun everyRegisteredCurrencyCommitsViaInventoryPacket(helper: GameTestHelper) {
        val player = testPlayer(helper, "affix-currencies")
        val part = checkNotNull(net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
            net.minecraft.resources.ResourceLocation("tconstruct:pick_head")
        ) as? ToolPartItem)
        val base = part.withMaterial(MaterialId("tconstruct", "wood"))
        // Keep independently identifiable prefix and suffix tags to verify what each seal preserves.
        fun roll(id: String): CompoundTag {
            val definition = checkNotNull(TConAffixRewards.definition(id))
            return TConAffixRewards.createAffix(definition, definition.tiers.last(), "tconstruct:pick_head", RandomSource.create(100L))
        }
        val prefix = roll("vital_temper")
        val suffix = roll("of_long_service")
        for (type in AffixCurrencyType.entries) {
            val source = AffixItems.stack(type, 2)
            helper.assertTrue(AffixItems.type(source) == type, "$type resolves to the wrong registered item")
            val target = base.copy()
            val before = if (type == AffixCurrencyType.ADD) emptyList() else listOf(prefix, suffix)
            TConAffixRewards.writeToolAffixes(target, before)
            player.inventory.setItem(0, source)
            player.inventory.setItem(1, target)
            player.random.setSeed(if (type == AffixCurrencyType.MUTATE) firstSeed { it < 0.35f } else 438L)
            val packet = AffixInventoryActionPacket(player.containerMenu.containerId, 0, 1, type.name,
                AffixNetwork.fingerprint(target), type.ordinal.toLong() + 1L)
            AffixNetwork.handle(packet, player)
            val after = TConAffixRewards.existingToolAffixes(target)
            helper.assertTrue(source.count == 1, "$type did not consume exactly one of the registered items")
            helper.assertTrue(part.getMaterial(target) == part.getMaterial(base) && target.count == 1,
                "$type changed the surviving part's material or count")
            val effectMatches = when (type) {
                AffixCurrencyType.RECAST -> after.isNotEmpty() && after.none { it in before }
                AffixCurrencyType.ADD -> after.size == 1
                AffixCurrencyType.REMOVE -> after.size == 1 && after.single() in before
                AffixCurrencyType.PRESERVE_PREFIXES -> prefix in after && suffix !in after &&
                    after.count { it.getString("kind") == "prefix" } == 1 && after.any { it.getString("kind") == "suffix" }
                AffixCurrencyType.PRESERVE_SUFFIXES -> suffix in after && prefix !in after &&
                    after.count { it.getString("kind") == "suffix" } == 1 && after.any { it.getString("kind") == "prefix" }
                AffixCurrencyType.MUTATE -> target.tag?.getBoolean(AffixCrafting.MUTATION_LOCKED_TAG) == true &&
                    after.dropLast(1) == before && after.lastOrNull()?.getString("kind") == "implicit"
            }
            helper.assertTrue(effectMatches, "$type applied the wrong affix change: $after")
            AffixNetwork.handle(packet, player)
            helper.assertTrue(source.count == 1 && TConAffixRewards.existingToolAffixes(target) == after,
                "$type changed the inventory again on replay")
        }
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun currenciesAndSalvageRespectTransactionalGuards(helper: GameTestHelper) {
        val base = TConAffixRewards.rollAffixedPart(RandomSource.create(991L), AffixOrigin.GLOBAL, "gametest")
        helper.assertTrue(base != null, "Could not create currency target")
        val originalAffixes = TConAffixRewards.existingToolAffixes(base!!)
        helper.assertTrue(originalAffixes.isNotEmpty(), "Currency target has no affixes")

        val recast = base.copy()
        helper.assertTrue(
            AffixCrafting.apply(recast, AffixCurrencyType.RECAST, RandomSource.create(1L)) == AffixOperationResult.APPLIED,
            "Recasting did not apply"
        )

        val add = base.copy()
        TConAffixRewards.writeToolAffixes(add, originalAffixes.take(1))
        helper.assertTrue(
            AffixCrafting.apply(add, AffixCurrencyType.ADD, RandomSource.create(2L)) == AffixOperationResult.APPLIED,
            "Grafting did not add an affix"
        )
        helper.assertTrue(TConAffixRewards.existingToolAffixes(add).size == 2, "Grafting did not add exactly one affix")

        val profile = TConAffixRewards.partProfile(base)
        helper.assertTrue(profile != null, "Currency target has no registered part profile")
        val sixAffixes = TConAffixRewards.rollAffixes(
            profile!!.itemId,
            profile.family,
            RandomSource.create(21L),
            targetCount = 6
        )
        val full = base.copy()
        TConAffixRewards.writeToolAffixes(full, sixAffixes)
        helper.assertTrue(
            AffixCrafting.apply(full, AffixCurrencyType.ADD, RandomSource.create(22L)) == AffixOperationResult.FULL,
            "Grafting a six-affix part did not fail safely"
        )

        val preservePrefixes = base.copy()
        TConAffixRewards.writeToolAffixes(preservePrefixes, sixAffixes)
        helper.assertTrue(
            AffixCrafting.apply(preservePrefixes, AffixCurrencyType.PRESERVE_PREFIXES, RandomSource.create(23L)) == AffixOperationResult.APPLIED,
            "Prefix preservation did not apply to a populated two-sided part"
        )
        val preserveSuffixes = base.copy()
        TConAffixRewards.writeToolAffixes(preserveSuffixes, sixAffixes)
        helper.assertTrue(
            AffixCrafting.apply(preserveSuffixes, AffixCurrencyType.PRESERVE_SUFFIXES, RandomSource.create(24L)) == AffixOperationResult.APPLIED,
            "Suffix preservation did not apply to a populated two-sided part"
        )
        val oneSided = base.copy()
        TConAffixRewards.writeToolAffixes(oneSided, sixAffixes.filter { it.getString("kind") == "prefix" })
        helper.assertTrue(
            AffixCrafting.apply(oneSided, AffixCurrencyType.PRESERVE_PREFIXES, RandomSource.create(25L)) == AffixOperationResult.NEEDS_BOTH_SIDES,
            "Preservation did not reject a one-sided part"
        )

        val remove = base.copy()
        TConAffixRewards.writeToolAffixes(remove, originalAffixes.take(1))
        helper.assertTrue(
            AffixCrafting.apply(remove, AffixCurrencyType.REMOVE, RandomSource.create(3L)) == AffixOperationResult.APPLIED,
            "Shearing did not apply"
        )
        helper.assertTrue(
            AffixCrafting.apply(remove, AffixCurrencyType.REMOVE, RandomSource.create(4L)) == AffixOperationResult.NO_AFFIXES,
            "Shearing an empty part did not fail safely"
        )

        val multiRemove = base.copy()
        val shearedAffixes = sixAffixes.take(3)
        TConAffixRewards.writeToolAffixes(multiRemove, shearedAffixes)
        helper.assertTrue(
            AffixCrafting.apply(multiRemove, AffixCurrencyType.REMOVE, RandomSource.create(26L)) == AffixOperationResult.APPLIED,
            "Shearing a populated part did not apply"
        )
        val survivors = TConAffixRewards.existingToolAffixes(multiRemove)
        helper.assertTrue(survivors.size == shearedAffixes.size - 1, "Shearing removed more than one affix")
        helper.assertTrue(
            survivors.all { survivor -> shearedAffixes.any { original -> original == survivor } },
            "Shearing did not preserve the surviving affix data"
        )

        val locked = base.copy()
        locked.orCreateTag.putBoolean(AffixCrafting.MUTATION_LOCKED_TAG, true)
        helper.assertTrue(
            AffixCrafting.apply(locked, AffixCurrencyType.MUTATE, RandomSource.create(5L)) == AffixOperationResult.LOCKED,
            "Mutation lock did not prevent a second mutation"
        )

        val survivingMutation = base.copy()
        val survivalSeed = firstSeed { it < 0.80f }
        helper.assertTrue(
            AffixCrafting.apply(survivingMutation, AffixCurrencyType.MUTATE, RandomSource.create(survivalSeed)) == AffixOperationResult.APPLIED,
            "Surviving mutation did not apply"
        )
        helper.assertTrue(survivingMutation.tag?.getBoolean(AffixCrafting.MUTATION_LOCKED_TAG) == true, "Surviving mutation was not locked")

        val destroyedMutation = base.copy()
        val destructionSeed = firstSeed { it >= 0.80f }
        helper.assertTrue(
            AffixCrafting.apply(destroyedMutation, AffixCurrencyType.MUTATE, RandomSource.create(destructionSeed)) == AffixOperationResult.DESTROYED,
            "Destructive mutation did not report destruction"
        )
        helper.assertTrue(destroyedMutation.isEmpty, "Destructive mutation did not consume the part")

        val player = testPlayer(helper, "no-refund")
        val oldPart = base.copy().apply { orCreateTag.putInt("part_affixes_salvage_band", 4) }
        player.inventory.setItem(1, oldPart)
        val snapshot = player.inventory.items.map { it.copy() }
        repeat(2) { attempt ->
            AffixNetwork.handle(AffixInventoryActionPacket(player.containerMenu.containerId, -1, 1, "",
                AffixNetwork.fingerprint(oldPart), 100L + attempt), player)
            helper.assertTrue(snapshot.indices.all { ItemStack.matches(snapshot[it], player.inventory.getItem(it)) },
                "A currency-free request changed a legacy part or paid out a refund")
        }
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 80)
    @JvmStatic
    fun assembledToolReceivesCompatiblePartAffixesAndRebuildsStats(helper: GameTestHelper) {
        val item = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
            net.minecraft.resources.ResourceLocation("tconstruct:pickaxe")
        ) as? IModifiable
        helper.assertTrue(item != null, "TConstruct pickaxe is unavailable")
        val wood = MaterialRegistry.getInstance().getMaterial(MaterialId("tconstruct", "wood"))
        helper.assertTrue(wood != IMaterial.UNKNOWN, "TConstruct wood material is unavailable")
        val tool = ToolStack.createTool(
            item!!.asItem(),
            item.toolDefinition,
            MaterialNBT(List(3) { MaterialVariant.of(wood) })
        ).also { it.rebuildStats() }.createStack()

        val head = net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(
            net.minecraft.resources.ResourceLocation("tconstruct:pick_head")
        ) as? ToolPartItem
        helper.assertTrue(head != null, "TConstruct pick head is unavailable")
        val affixedHead = head!!.withMaterial(wood.identifier)
        fun roll(id: String): CompoundTag {
            val definition = checkNotNull(TConAffixRewards.definition(id))
            return TConAffixRewards.createAffix(definition, definition.tiers.first(), "tconstruct:pick_head", RandomSource.create(33L))
        }
        checkFieldMaintenance(helper, head, roll("vital_temper"))
        val damage = roll("vital_temper")
        val incompatible = roll("straight_shot")
        TConAffixRewards.writeToolAffixes(affixedHead, listOf(damage, incompatible))

        helper.assertTrue(TConAffixRewards.transferAffixes(tool, listOf(affixedHead)), "Part affixes did not transfer to assembled tool")
        val transferred = TConAffixRewards.existingToolAffixes(tool)
        helper.assertTrue(transferred.size == 1, "Incompatible projectile affix was not filtered from pickaxe")
        helper.assertTrue(TConAffixRewards.rolls(transferred.single()).single().first == "tconstruct:attack_damage", "Expected damage affix was not retained")
        val toolStack = ToolStack.from(tool)
        helper.assertTrue(
            toolStack.persistentData.getCompound(AffixModifiers.MULTIPLIERS_KEY).getFloat("tconstruct:attack_damage") > 1.0f,
            "Transferred damage multiplier was not persisted"
        )
        helper.assertTrue(toolStack.getUpgrades().getLevel(AffixModifiers.STAT_DRIVER.id) == 1, "Affix stat driver was not installed")

        val hybrid = roll("of_clean_geometry")
        val rolls = TConAffixRewards.rolls(hybrid).toMap()
        val speed = ToolStats.ATTACK_SPEED
        val mining = ToolStats.MINING_SPEED
        val baseSpeed = toolStack.stats.get(speed)
        val baseMining = toolStack.stats.get(mining)
        TConAffixRewards.writeToolAffixes(affixedHead, listOf(hybrid))
        TConAffixRewards.transferAffixes(tool, listOf(affixedHead))
        val updated = ToolStack.from(tool)
        val entry = updated.modifierList.single { it.id == AffixModifiers.STAT_DRIVER.id }
        val hook = entry.getHook(ModifierHooks.TOOLTIP)
        val miningRow = mining.formatValue((baseMining * (1 + rolls.getValue("tconstruct:mining_speed"))).toFloat())
        val speedRow = speed.formatValue((baseSpeed * (1 + rolls.getValue("tconstruct:attack_speed"))).toFloat())
        for (key in listOf(TooltipKey.NORMAL, TooltipKey.SHIFT)) {
            val rows = mutableListOf(mining.formatValue(updated.stats.get(mining)))
            hook.addTooltip(updated, entry, null, rows, key, TooltipFlag.Default.NORMAL)
            helper.assertTrue(rows == listOf(miningRow), "Tooltip changed mining twice or added an absent speed row")
            rows.add(speed.formatValue(updated.stats.get(speed)))
            hook.addTooltip(updated, entry, null, rows, key, TooltipFlag.Default.NORMAL)
            helper.assertTrue(rows == listOf(miningRow, speedRow), "Tooltip did not show the affixed mining and melee speeds")
        }
        helper.succeed()
    }

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 2400)
    @JvmStatic
    fun affixMatrixCoversEverySlotDefinitionAndTier(helper: GameTestHelper) =
        TConAffixMatrixGameTests.run(helper, TConAffixMatrixGameTests.Lane.SINGLE_TIERS)

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 2400)
    @JvmStatic
    fun affixMatrixCoversLegalPairsAcrossSlots(helper: GameTestHelper) =
        TConAffixMatrixGameTests.run(helper, TConAffixMatrixGameTests.Lane.PAIRS)

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 2400)
    @JvmStatic
    fun affixMatrixCoversFullLoadoutsAndPersistence(helper: GameTestHelper) =
        TConAffixMatrixGameTests.run(helper, TConAffixMatrixGameTests.Lane.LOADOUTS)

    @GameTest(templateNamespace = "minecraft", template = "empty", timeoutTicks = 1200)
    @JvmStatic
    fun repeatedPartSwapsMatchFreshToolStats(helper: GameTestHelper) = TConAffixMatrixGameTests.runReparting(helper)

    private fun firstSeed(predicate: (Float) -> Boolean): Long {
        for (seed in 0L until 100_000L) {
            if (predicate(RandomSource.create(seed).nextFloat())) return seed
        }
        error("Could not find deterministic mutation seed")
    }

    private fun testPlayer(helper: GameTestHelper, name: String): ServerPlayer = ServerPlayer(
        helper.level.server,
        helper.level,
        GameProfile(UUID.randomUUID(), name)
    )

    private fun inventoryParts(player: ServerPlayer): List<ItemStack> =
        (0 until player.inventory.containerSize)
            .map(player.inventory::getItem)
            .filter { it.item is ToolPartItem }

    private fun assertStampedReward(
        helper: GameTestHelper,
        reward: ItemStack,
        origin: AffixOrigin,
        provenance: String = "cache"
    ) {
        val part = reward.item as? ToolPartItem
        helper.assertTrue(part != null, "Reward is not a ToolPartItem")
        helper.assertTrue(part!!.getMaterial(reward) != IMaterial.UNKNOWN_ID, "Reward has an unknown material")
        val affixes = TConAffixRewards.existingToolAffixes(reward)
        helper.assertTrue(affixes.isNotEmpty(), "Reward has no affixes")
        helper.assertTrue(affixes.all { affix ->
            affix.contains("rolls") && !affix.contains(TConAffixRewards.SOURCE_SLOT) &&
                !affix.contains("stat") && !affix.contains("percent") &&
                (TConAffixRewards.rolls(affix).isNotEmpty() || TConAffixRewards.grantedModifiers(affix).isNotEmpty())
        }, "Reward does not use the current part-affix format")
        val tag = reward.tag
        helper.assertTrue(tag != null, "Reward has no metadata")
        helper.assertTrue(tag!!.getString(AffixCrafting.ORIGIN_TAG) == origin.id, "Reward origin does not match ${origin.id}")
        helper.assertTrue(tag.getString(AffixCrafting.PROVENANCE_TAG) == provenance, "Reward provenance does not match $provenance")
        helper.assertTrue(tag.getBoolean(AffixCrafting.NATURAL_TAG), "Reward is not marked natural")
        helper.assertTrue(tag.allKeys.none { it.startsWith("part_affixes_salvage_") }, "New reward contains salvage metadata")
    }
}
