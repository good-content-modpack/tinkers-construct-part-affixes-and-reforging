package com.goodcontent.partaffixes

import net.minecraftforge.eventbus.api.SubscribeEvent
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AffixClientEventsTest {
    @Test
    fun forgeAutoSubscriberUsesStaticClientHandlers() {
        // Reflect on method flags only; reading the subscriber annotation starts FML in a plain JVM.
        val handlers = AffixClientEvents::class.java.methods.filter { it.isAnnotationPresent(SubscribeEvent::class.java) }
        assertEquals(setOf("onMousePressed", "onKeyPressed", "onClosing", "onForeground"), handlers.map { it.name }.toSet())
        handlers.forEach { assertTrue(Modifier.isStatic(it.modifiers), "Forge skips instance method ${it.name}") }
    }
}
