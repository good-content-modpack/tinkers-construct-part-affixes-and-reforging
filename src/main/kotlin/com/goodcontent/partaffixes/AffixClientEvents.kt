package com.goodcontent.partaffixes

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.ContainerScreenEvent
import net.minecraftforge.client.event.ScreenEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.lwjgl.glfw.GLFW

@Mod.EventBusSubscriber(modid = TConAffixesMod.MOD_ID, value = [Dist.CLIENT])
internal object AffixClientEvents {
    private data class Armed(val slot: Int, val type: AffixCurrencyType)
    private var armed: Armed? = null
    private var nonce = 0L

    // Forge registers this annotated class, not the Kotlin object instance.
    @JvmStatic
    @SubscribeEvent
    fun onMousePressed(event: ScreenEvent.MouseButtonPressed.Pre) {
        val screen = event.screen as? AbstractContainerScreen<*> ?: return
        val player = Minecraft.getInstance().player ?: return
        val hovered = screen.slotUnderMouse

        if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (hovered != null && isPlayerSlot(hovered, player.inventory)) {
                val type = AffixItems.type(hovered.item)
                if (type != null) {
                    armed = Armed(hovered.containerSlot, type)
                    player.displayClientMessage(Component.translatable("message.part_affixes.armed", hovered.item.hoverName), true)
                    event.isCanceled = true
                    return
                }
                if (armed == null && Screen.hasShiftDown() && AffixCrafting.canTarget(hovered.item) &&
                    TConAffixRewards.existingToolAffixes(hovered.item).isNotEmpty()) {
                    openConfirmation(screen, request(screen, null, hovered))
                    event.isCanceled = true
                    return
                }
            }
            if (armed != null) {
                armed = null
                event.isCanceled = true
            }
            return
        }

        if (event.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return
        val selected = armed ?: return
        val source = player.inventory.getItem(selected.slot)
        if (AffixItems.type(source) != selected.type) {
            armed = null
            return
        }
        if (hovered == null || !isPlayerSlot(hovered, player.inventory) || !AffixCrafting.canTarget(hovered.item)) return
        event.isCanceled = true
        val packet = request(screen, selected, hovered)
        if (selected.type == AffixCurrencyType.MUTATE) {
            openConfirmation(screen, packet)
            return
        }
        AffixNetwork.send(packet)
        if (!Screen.hasShiftDown() || source.count <= 1) armed = null
    }

    @JvmStatic
    @SubscribeEvent
    fun onKeyPressed(event: ScreenEvent.KeyPressed.Pre) {
        if (event.keyCode == InputConstants.KEY_ESCAPE && armed != null) {
            armed = null
            event.isCanceled = true
        }
    }

    @JvmStatic
    @SubscribeEvent
    fun onClosing(event: ScreenEvent.Closing) {
        if (event.screen is AbstractContainerScreen<*>) armed = null
    }

    @JvmStatic
    @SubscribeEvent
    fun onForeground(event: ContainerScreenEvent.Render.Foreground) {
        val selected = armed ?: return
        val screen = event.containerScreen
        val player = Minecraft.getInstance().player ?: return
        if (AffixItems.type(player.inventory.getItem(selected.slot)) != selected.type) {
            armed = null
            return
        }
        screen.menu.slots.filter { slot ->
            isPlayerSlot(slot, player.inventory) && (slot.containerSlot == selected.slot || AffixCrafting.canTarget(slot.item))
        }.forEach { slot ->
            val color = if (slot.containerSlot == selected.slot) 0x80FFD54F.toInt() else 0x6035D7FF
            // Forge's foreground pose is already translated to the container origin.
            event.guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, color)
        }
        val font = Minecraft.getInstance().font
        event.guiGraphics.drawCenteredString(
            font,
            Component.translatable("message.part_affixes.targeting").withStyle(ChatFormatting.AQUA),
            screen.width / 2 - screen.guiLeft,
            screen.height - screen.guiTop - font.lineHeight - 4,
            0xFFFFFF
        )
    }

    private fun openConfirmation(parent: AbstractContainerScreen<*>, packet: AffixInventoryActionPacket) {
        val key = if (packet.salvage) "salvage" else "mutate"
        val title = Component.translatable("screen.part_affixes.$key.title")
        val message = Component.translatable("screen.part_affixes.$key.message")
        Minecraft.getInstance().execute {
            Minecraft.getInstance().setScreen(ConfirmScreen({ accepted ->
                Minecraft.getInstance().setScreen(parent)
                armed = null
                // Keep the fingerprint from the click: a server slot update can arrive during the dialog.
                if (accepted) AffixNetwork.send(packet)
            }, title, message))
        }
    }

    private fun request(screen: AbstractContainerScreen<*>, selected: Armed?, target: Slot): AffixInventoryActionPacket =
        AffixInventoryActionPacket(
            screen.menu.containerId,
            selected?.slot ?: -1,
            target.containerSlot,
            selected?.type?.name.orEmpty(),
            AffixNetwork.fingerprint(target.item),
            nextNonce(),
            selected == null
        )

    private fun nextNonce(): Long {
        // Wall-clock time keeps the sequence increasing when a client restarts while the server stays online.
        val now = System.currentTimeMillis()
        nonce = maxOf(nonce + 1, now)
        return nonce
    }

    private fun isPlayerSlot(slot: Slot, inventory: Inventory): Boolean = slot.container === inventory
}
