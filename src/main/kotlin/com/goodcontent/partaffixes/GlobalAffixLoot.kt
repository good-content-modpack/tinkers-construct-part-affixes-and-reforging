package com.goodcontent.partaffixes

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobSpawnType
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.storage.loot.LootPool
import net.minecraft.world.level.storage.loot.entries.LootItem
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue
import net.minecraftforge.event.LootTableLoadEvent
import net.minecraftforge.event.entity.living.LivingDropsEvent
import net.minecraftforge.event.entity.living.MobSpawnEvent
import net.minecraftforge.eventbus.api.SubscribeEvent

object GlobalAffixLoot {
    private val ratlantis = ResourceLocation("rats", "ratlantis")

    internal data class KillDropRates(val part: Double, val currency: Double)

    internal fun killDropRates(dimension: ResourceLocation): KillDropRates? = when {
        dimension == ratlantis -> null
        AffixOrigins.usesFontDropRates(dimension) -> KillDropRates(TConAffixConfig.fontDropChance(), TConAffixConfig.fontCurrencyChance())
        else -> KillDropRates(TConAffixConfig.hostileDropChance(), TConAffixConfig.hostileCurrencyChance())
    }

    @SubscribeEvent
    fun onFinalizeSpawn(event: MobSpawnEvent.FinalizeSpawn) {
        if (event.spawnType == MobSpawnType.SPAWNER) AffixKillEligibility.markSpawnerOrigin(event.entity)
    }

    @SubscribeEvent
    fun onLivingDrops(event: LivingDropsEvent) {
        val level = event.entity.level()
        if (level.isClientSide || event.entity !is Mob || event.entity.type.category != net.minecraft.world.entity.MobCategory.MONSTER) return
        val killer = event.source.entity as? ServerPlayer ?: return
        if (!AffixKillEligibility.isEligible(event.entity as Mob, killer)) return
        val dimension = level.dimension().location()
        val rates = killDropRates(dimension) ?: return
        val origin = AffixOrigins.fromDimension(dimension)
        if (level.random.nextDouble() < rates.part) {
            val entityId = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(event.entity.type)?.toString() ?: "monster"
            TConAffixRewards.rollAffixedPart(level.random, origin, entityId)?.let { part ->
                event.drops += ItemEntity(level, event.entity.x, event.entity.y, event.entity.z, part)
            }
        }
        if (level.random.nextDouble() < rates.currency) {
            val currency = rollKillCurrency(level.random)
            event.drops += ItemEntity(level, event.entity.x, event.entity.y, event.entity.z, AffixItems.stack(currency))
            if (currency == AffixCurrencyType.PRESERVE_PREFIXES || currency == AffixCurrencyType.PRESERVE_SUFFIXES) {
                killer.playNotifySound(net.minecraft.sounds.SoundEvents.AMETHYST_BLOCK_CHIME, net.minecraft.sounds.SoundSource.PLAYERS, 0.7f, 1.25f)
            }
        }
    }

    @SubscribeEvent
    fun onLootTableLoad(event: LootTableLoadEvent) {
        val id: ResourceLocation = event.name
        if (!id.path.startsWith("chests/")) return
        event.table.addPool(
            LootPool.lootPool()
                .name("part_affixes:affixed_part_cache")
                .setRolls(ConstantValue.exactly(1f))
                .`when`(LootItemRandomChanceCondition.randomChance(TConAffixConfig.chestCacheChance().toFloat()))
                .add(LootItem.lootTableItem(AffixItems.CACHE.get()))
                .build()
        )
        event.table.addPool(
            LootPool.lootPool()
                .name("part_affixes:reforging_currency")
                .setRolls(ConstantValue.exactly(1f))
                .`when`(LootItemRandomChanceCondition.randomChance(TConAffixConfig.chestCurrencyChance().toFloat()))
                .add(LootItem.lootTableItem(AffixItems.RECASTING_FLUX.get()).setWeight(55))
                .add(LootItem.lootTableItem(AffixItems.SHEARING_FLUX.get()).setWeight(25))
                .add(LootItem.lootTableItem(AffixItems.GRAFTING_FLUX.get()).setWeight(18))
                .add(LootItem.lootTableItem(AffixItems.RUINOUS_FLUX.get()).setWeight(2))
                .build()
        )
    }

    internal fun rollKillCurrency(random: net.minecraft.util.RandomSource): AffixCurrencyType {
        val roll = random.nextInt(100)
        return when {
            roll < 45 -> AffixCurrencyType.RECAST
            roll < 70 -> AffixCurrencyType.REMOVE
            roll < 85 -> AffixCurrencyType.ADD
            roll < 90 -> AffixCurrencyType.PRESERVE_PREFIXES
            roll < 95 -> AffixCurrencyType.PRESERVE_SUFFIXES
            else -> AffixCurrencyType.MUTATE
        }
    }
}
