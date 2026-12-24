package com.goodcontent.partaffixes

import net.minecraft.resources.ResourceLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AffixKillEligibilityTest {
    @Test
    fun `spawner origin rejects both part and currency reward path before loot mutation`() {
        assertFalse(AffixKillEligibility.isEligible(directPlayer = true, spawnerOrigin = true))
    }

    @Test
    fun `direct player source is the only non-spawner affix attribution`() {
        assertTrue(AffixKillEligibility.isEligible(directPlayer = true, spawnerOrigin = false))
        assertFalse(AffixKillEligibility.isEligible(directPlayer = false, spawnerOrigin = false))
    }

    @Test
    fun `Bumblezone uses Font rates without changing the shared reward pool`() {
        val global = GlobalAffixLoot.KillDropRates(0.015, 0.10)
        val font = GlobalAffixLoot.KillDropRates(0.04, 0.16)
        for (id in listOf("minecraft:overworld", "minecraft:the_end")) {
            assertEquals(global, GlobalAffixLoot.killDropRates(ResourceLocation(id)), id)
        }
        val bumblezone = ResourceLocation("the_bumblezone:the_bumblezone")
        for (id in listOf(ResourceLocation("minecraft:the_nether"), ResourceLocation("aether:the_aether"), bumblezone)) {
            assertEquals(font, GlobalAffixLoot.killDropRates(id), id.toString())
        }
        assertEquals(AffixOrigin.NETHER, AffixOrigins.fromDimension(ResourceLocation("minecraft:the_nether")))
        assertEquals(AffixOrigin.AETHER, AffixOrigins.fromDimension(ResourceLocation("aether:the_aether")))
        assertEquals(AffixOrigin.GLOBAL, AffixOrigins.fromDimension(bumblezone))
        assertNull(GlobalAffixLoot.killDropRates(ResourceLocation("rats:ratlantis")))
    }

    @Test
    fun `chest defaults favor currency over caches`() {
        assertEquals(0.06, TConAffixConfig.chestCacheChance())
        assertEquals(0.15, TConAffixConfig.chestCurrencyChance())
    }
}
