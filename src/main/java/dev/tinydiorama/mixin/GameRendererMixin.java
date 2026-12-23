package dev.tinydiorama.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.tinydiorama.DioramaRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	/** While the miniature is drawn, everything uses its own light instead of the flat GUI light. */
	@ModifyReturnValue(method = "lightmap", at = @At("RETURN"))
	private GpuTextureView tinyDiorama$lightmap(GpuTextureView original) {
		GpuTextureView own = DioramaRenderer.activeLightmap();
		return own != null ? own : original;
	}

	/** Decided once per frame, so that the world is either prepared and drawn or neither. */
	@Unique
	private boolean tinyDiorama$worldHidden;

	@Inject(method = "extract", at = @At("HEAD"))
	private void tinyDiorama$checkWorld(CallbackInfo info) {
		this.tinyDiorama$worldHidden = DioramaRenderer.coversWorld();
	}

	@WrapWithCondition(method = "extract", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extract(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V"))
	private boolean tinyDiorama$prepareWorld(LevelExtractor extractor, DeltaTracker deltaTracker, Camera camera, float partialTicks) {
		return !this.tinyDiorama$worldHidden;
	}

	@WrapWithCondition(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;)V"))
	private boolean tinyDiorama$drawWorld(GameRenderer renderer, DeltaTracker deltaTracker) {
		return !this.tinyDiorama$worldHidden;
	}

	/** The picture for the world list must not be taken while there is no world to see. */
	@WrapWithCondition(method = "render", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/GameRenderer;tryTakeScreenshotIfNeeded()V"))
	private boolean tinyDiorama$takeWorldIcon(GameRenderer renderer) {
		return !this.tinyDiorama$worldHidden;
	}
}
