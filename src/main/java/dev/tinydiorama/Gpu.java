package dev.tinydiorama;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.RenderPipelines;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** The few graphics calls that differ between Minecraft versions. */
final class Gpu {
	static final RenderPipeline GUI = RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA;

	static ColorTargetState target(GpuFormat format) {
		return new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL);
	}

	/** @param clear whether to empty the textures first */
	static RenderPass pass(String name, GpuTextureView color, @Nullable GpuTextureView depth, boolean clear) {
		return RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> name, color,
				clear ? Optional.of(new Vector4f()) : Optional.empty(), depth, clear && depth != null ? OptionalDouble.of(0.0) : OptionalDouble.empty());
	}

	static void setPipeline(RenderPass pass, RenderPipeline pipeline) {
		pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
	}

	private Gpu() {
	}
}
