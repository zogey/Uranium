package dev.uranium.client.mixin.terrain.campfire_food;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.uranium.client.entity.CampfireFood;
import net.minecraft.client.renderer.blockentity.CampfireRenderer;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CampfireRenderer.class)
abstract class CampfireRendererMixin {
   private static final String EXTRACT = "extractRenderState(Lnet/minecraft/world/level/block/entity/CampfireBlockEntity;Lnet/minecraft/client/renderer/blockentity/state/CampfireRenderState;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V";

   /** The first number is the seed, the second the place. */
   @WrapOperation(method = EXTRACT, at = @At(value = "NEW", target = "()Lnet/minecraft/client/renderer/item/ItemStackRenderState;"))
   private ItemStackRenderState uranium$nothingForNoFood(
      Operation<ItemStackRenderState> original, @Local(argsOnly = true) CampfireBlockEntity fire, @Local(ordinal = 1) int place
   ) {
      return CampfireFood.isOn() && fire.getItems().get(place).isEmpty() ? CampfireFood.NOTHING : original.call();
   }

   @WrapOperation(
      method = EXTRACT,
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/item/ItemModelResolver;updateForTopItem(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/ItemOwner;I)V"
      )
   )
   private void uranium$notForNoFood(
      ItemModelResolver resolver,
      ItemStackRenderState state,
      ItemStack food,
      ItemDisplayContext context,
      @Nullable Level level,
      @Nullable ItemOwner owner,
      int seed,
      Operation<Void> original
   ) {
      if (state != CampfireFood.NOTHING) {
         original.call(resolver, state, food, context, level, owner, seed);
      }
   }
}
