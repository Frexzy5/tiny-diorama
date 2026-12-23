package dev.tinydiorama;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** The few graphics calls that differ between Minecraft versions. */
final class Gpu {
	static final GuiPipeline GUI = GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA;
	private static final RenderPassLayout FLOAT_COLOR = RenderPassLayout.simple("Tiny Diorama float", GpuFormat.RGBA16_FLOAT);

	static ColorTargetState target(GpuFormat format) {
		return ColorTargetState.DEFAULT;
	}

	/** @param clear whether to empty the textures first */
	static RenderPass pass(String name, GpuTextureView color, @Nullable GpuTextureView depth, boolean clear) {
		RenderPassLayout layout = depth != null ? RenderPassLayouts.COLOR_DEPTH
				: color.texture().getFormat() == GpuFormat.RGBA16_FLOAT ? FLOAT_COLOR : RenderPassLayouts.COLOR_ONLY;
		return RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> name, layout, color,
				clear ? Optional.of(new Vector4f()) : Optional.empty(), depth, clear && depth != null ? OptionalDouble.of(0.0) : OptionalDouble.empty());
	}

	static void setPipeline(RenderPass pass, RenderPipeline pipeline) {
		pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
	}

	private Gpu() {
	}
}
