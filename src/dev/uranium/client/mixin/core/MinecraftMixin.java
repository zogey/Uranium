package dev.uranium.client.mixin.core;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.uranium.client.menu.MenuPack;
import dev.uranium.client.metal.MetalNotice;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.PackResources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, priority = 1500)
abstract class MinecraftMixin {
   @ModifyExpressionValue(
      method = {"<init>", "reloadResourcePacks(ZLnet/minecraft/client/GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;"},
      at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/repository/PackRepository;openAllSelected()Ljava/util/List;"),
      require = 0
   )
   private List<PackResources> uranium$addOurFiles(List<PackResources> packs) {
      return MenuPack.addTo(packs);
   }

   @Inject(method = "onGameLoadFinished", at = @At("TAIL"), require = 0)
   private void uranium$tellWhoNeedsVulkan(CallbackInfo ci) {
      MetalNotice.show((Minecraft)(Object)this);
   }
}
