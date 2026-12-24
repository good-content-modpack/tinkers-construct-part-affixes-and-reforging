package com.goodcontent.partaffixes.mixin;

import com.goodcontent.partaffixes.TConAffixRewards;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import slimeknights.tconstruct.library.tools.nbt.LazyToolStack;
import slimeknights.tconstruct.tables.block.entity.inventory.TinkerStationContainerWrapper;
import slimeknights.tconstruct.tables.block.entity.table.TinkerStationBlockEntity;

@Mixin(value = TinkerStationBlockEntity.class, remap = false)
abstract class TinkerStationResultMixin {
    @Shadow @Final private TinkerStationContainerWrapper inventoryWrapper;
    @Shadow private LazyToolStack result;

    @Inject(method = "calcResult", at = @At("RETURN"), cancellable = true)
    private void affixCalculatedResult(Player player, CallbackInfoReturnable<ItemStack> cir) {
        ItemStack affixed = TConAffixRewards.affixedStationResult(cir.getReturnValue(), inventoryWrapper);
        if (affixed != null) {
            // The panel reads the LazyToolStack, whereas the result slot uses calcResult's return.
            result = LazyToolStack.from(affixed);
            cir.setReturnValue(affixed);
        }
    }
}
