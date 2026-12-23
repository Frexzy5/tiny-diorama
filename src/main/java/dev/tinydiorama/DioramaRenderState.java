package dev.tinydiorama;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** @param focus point of the model that is sharp */
public record DioramaRenderState(DioramaScene scene, DioramaCamera camera, Vector3f focus, boolean photo, @Nullable VideoRecorder video, int x1, int y1)
		implements PictureInPictureRenderState {
	@Override
	public int x0() {
		return 0;
	}

	@Override
	public int y0() {
		return 0;
	}

	@Override
	public float scale() {
		return 1.0F;
	}

	@Override
	public @Nullable ScreenRectangle scissorArea() {
		return null;
	}

	@Override
	public @Nullable ScreenRectangle bounds() {
		return new ScreenRectangle(0, 0, this.x1, this.y1);
	}
}
