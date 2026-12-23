package dev.tinydiorama.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.tinydiorama.DioramaRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	/** While the miniature is drawn, everything uses its own light instead of the flat GUI light. */
	@ModifyReturnValue(method = "lightmap", at = @At("RETURN"))
	private GpuTextureView tinyDiorama$lightmap(GpuTextureView original) {
		GpuTextureView own = DioramaRenderer.activeLightmap();
		return own != null ? own : original;
	}
}
