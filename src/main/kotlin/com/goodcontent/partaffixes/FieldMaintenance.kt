package com.goodcontent.partaffixes

import net.minecraft.core.NonNullList
import net.minecraft.core.RegistryAccess
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.inventory.CraftingContainer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingBookCategory
import net.minecraft.world.item.crafting.CustomRecipe
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer
import net.minecraft.world.level.Level
import net.minecraftforge.registries.DeferredRegister
import net.minecraftforge.registries.ForgeRegistries
import net.minecraftforge.server.ServerLifecycleHooks
import slimeknights.mantle.recipe.container.ISingleStackContainer
import slimeknights.tconstruct.library.recipe.TinkerRecipeTypes
import slimeknights.tconstruct.library.recipe.material.MaterialRecipe
import slimeknights.tconstruct.library.recipe.tinkerstation.ITinkerStationContainer
import slimeknights.tconstruct.library.tools.nbt.ToolStack
import slimeknights.tconstruct.library.tools.part.IToolPart
import slimeknights.tconstruct.tables.recipe.TinkerStationPartSwapping
import slimeknights.tconstruct.tables.recipe.TinkerStationRepairRecipe

/** One station operation per craft. Never give TCon the actual grid stacks or a whole stack of repair material. */
internal class FieldMaintenance(id: ResourceLocation, category: CraftingBookCategory) : CustomRecipe(id, category) {
    companion object {
        val registry = DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, TConAffixesMod.MOD_ID)
        val serializer = registry.register("field_maintenance") { SimpleCraftingRecipeSerializer(::FieldMaintenance) }
        private val swap = ResourceLocation("tconstruct", "tables/tinker_station_part_swapping")
        private val repair = ResourceLocation("tconstruct", "tables/tinker_station_repair")
    }

    override fun getSerializer(): SimpleCraftingRecipeSerializer<FieldMaintenance> = Companion.serializer.get()
    override fun canCraftInDimensions(width: Int, height: Int) = width * height >= 2
    override fun getRemainingItems(grid: CraftingContainer): NonNullList<ItemStack> =
        NonNullList.withSize(grid.containerSize, ItemStack.EMPTY)

    override fun matches(grid: CraftingContainer, level: Level) = !result(grid, level).isEmpty

    // The server owns vanilla crafting output. Do not cache a preview on the shared recipe instance.
    override fun assemble(grid: CraftingContainer, access: RegistryAccess): ItemStack =
        ServerLifecycleHooks.getCurrentServer()?.overworld()?.let { result(grid, it) } ?: ItemStack.EMPTY

    private fun result(grid: CraftingContainer, level: Level): ItemStack {
        var tool = ItemStack.EMPTY
        var input = ItemStack.EMPTY
        var toolColumn = 0
        var inputColumn = 0
        for (index in 0 until grid.containerSize) {
            val stack = grid.getItem(index)
            if (stack.isEmpty) continue
            if (TConAffixRewards.isBuiltTConTool(stack)) {
                if (!tool.isEmpty || stack.count != 1) return ItemStack.EMPTY
                tool = stack
                toolColumn = index % grid.width
            } else {
                if (!input.isEmpty) return ItemStack.EMPTY
                input = stack
                inputColumn = index % grid.width
            }
        }
        if (tool.isEmpty || input.isEmpty || input.hasCraftingRemainingItem()) return ItemStack.EMPTY
        return maintain(tool.copy(), input.copyWithCount(1), level, inputColumn - toolColumn)
    }

    private fun maintain(tool: ItemStack, input: ItemStack, level: Level, side: Int): ItemStack {
        val part = input.item as? IToolPart
        val before = ToolStack.from(tool)
        val layout = TConAffixRewards.partLayout(tool)
        val slot = if (part == null) 0 else {
            val id = ForgeRegistries.ITEMS.getKey(input.item).toString()
            val slots = layout.indices.filter { layout[it] == id }
            when {
                slots.size == 1 -> slots.single()
                slots.size == 2 && side < 0 -> slots.first()
                slots.size == 2 && side > 0 -> slots.last()
                else -> return ItemStack.EMPTY
            }
        }
        val station = object : ITinkerStationContainer {
            override fun getTinkerableStack() = tool
            override fun getInputCount() = maxOf(3, layout.size)
            override fun getInput(index: Int) = if (index == slot) input else ItemStack.EMPTY
            override fun getInputMaterial(index: Int): MaterialRecipe? = if (index != slot) null else
                level.recipeManager.getRecipeFor(TinkerRecipeTypes.MATERIAL.get(), ISingleStackContainer { input }, level).orElse(null)
        }
        val recipe = level.recipeManager.byKey(if (part == null) repair else swap).orElse(null)
        if (part == null) {
            // Repair kits have their own native grid recipe.
            if (recipe !is TinkerStationRepairRecipe || station.getInputMaterial(0) == null || !recipe.matches(station, level)) return ItemStack.EMPTY
            val validated = recipe.getValidatedResult(station, level.registryAccess())
            return if (validated.isSuccess) validated.result.stack else ItemStack.EMPTY
        }
        if (recipe !is TinkerStationPartSwapping || !recipe.matches(station, level) || slot >= before.materials.size()) return ItemStack.EMPTY
        val material = part.getMaterial(input)
        val same = before.getMaterial(slot).sameVariant(material)
        // Native same-material station operations repair instead of changing affixes. In the grid
        // deliberately replace the source in this slot, even when the original is at full durability.
        val out = if (same) tool.copy() else {
            val validated = recipe.getValidatedResult(station, level.registryAccess())
            if (!validated.isSuccess) return ItemStack.EMPTY
            validated.result.stack.copy()
        }
        if (!ToolStack.from(out).getMaterial(slot).sameVariant(material)) return ItemStack.EMPTY
        // Preserve the selected physical slot for same-material affix changes too.
        val changed = TConAffixRewards.transferAffixes(out, List(slot) { ItemStack.EMPTY } + input)
        if (same && !changed) return ItemStack.EMPTY
        val after = ToolStack.from(out)
        val max = tool.maxDamage
        if (max > 0 && out.maxDamage > 0) {
            // Round damage up so cycling different durability materials can never repair the tool.
            after.damage = ((before.damage.toLong() * out.maxDamage + max - 1) / max).toInt()
        }
        return if (ItemStack.matches(tool, out)) ItemStack.EMPTY else out
    }
}
