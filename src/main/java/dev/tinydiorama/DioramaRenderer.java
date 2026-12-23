package dev.tinydiorama;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;

/**
 * Draws the miniature in four steps: shadow map, studio and model at a higher resolution, shadows, and finally the lens with its
 * depth of field, which also scales the picture down.
 */
public final class DioramaRenderer extends PictureInPictureRenderer<DioramaRenderState> {
	private static final int SHADOW_SIZE = 4096;
	private static final int PHOTO_HEIGHT = 2160;
	private static final int SNOWFLAKES = 900;
	/** The glow is soft, so it is computed at a fraction of the size. */
	private static final int GLOW_SCALE = 4;
	private static final int VIDEO_FRAMES_AT_ONCE = 2;
	private static final int SAMPLES = 110;
	/** Enough while the picture is moving; it is drawn again properly as soon as it stands still. */
	private static final int SAMPLES_MOVING = 64;
	/** Water and fire only change once per tick, so a still picture is not drawn more often than that. Snow falls smoothly. */
	private static final long STILL_MS = 50L;
	private static final long SNOW_MS = 16L;
	private static final int UBO_SIZE;

	static {
		Std140SizeCalculator size = new Std140SizeCalculator().putMat4f().putMat4f().putMat4f();
		for (int i = 0; i < 12; i++) {
			size.putVec4();
		}
		UBO_SIZE = size.get();
	}

	private static final BindGroupLayout SCENE_INFO = BindGroupLayout.builder().withUniform("SceneInfo", UniformType.UNIFORM_BUFFER).build();
	private static final RenderPipeline BACKDROP = pipeline("backdrop", GpuFormat.RGBA8_UNORM)
			.withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, true)).build();
	private static final RenderPipeline COMPOSE = pipeline("compose", GpuFormat.RGBA16_FLOAT)
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("ColorSampler", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("DepthSampler", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("ShadowSampler", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
	private static final RenderPipeline LENS = pipeline("lens", GpuFormat.RGBA8_UNORM)
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("SceneSampler", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("GlowSampler", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
	private static final RenderPipeline GLOW_BRIGHT = pipeline("glow_bright", GpuFormat.RGBA16_FLOAT)
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("LampSampler", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("SceneSampler", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
	private static final RenderPipeline GLOW_ACROSS = pipeline("glow_blur", GpuFormat.RGBA16_FLOAT)
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("GlowSampler", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
	private static final RenderPipeline GLOW_DOWN = pipeline("glow_blur", GpuFormat.RGBA16_FLOAT)
			.withLocation(Identifier.fromNamespaceAndPath("tiny-diorama", "glow_blur_vertical")).withShaderDefine("VERTICAL")
			.withBindGroupLayout(BindGroupLayout.builder().withUniform("GlowSampler", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
	private static final RenderPipeline SNOW = pipeline("snow", GpuFormat.RGBA8_UNORM)
			.withVertexShader(Identifier.fromNamespaceAndPath("tiny-diorama", "snow")).withCull(false)
			.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true)).build();

	private static RenderPipeline.Builder pipeline(String name, GpuFormat output) {
		Identifier id = Identifier.fromNamespaceAndPath("tiny-diorama", name);
		return RenderPipeline.builder().withLocation(id).withVertexShader(Identifier.fromNamespaceAndPath("tiny-diorama", "screen")).withFragmentShader(id)
				.withBindGroupLayout(SCENE_INFO)
				.withColorTargetState(Gpu.target(output))
				.withPrimitiveTopology(PrimitiveTopology.TRIANGLES);
	}

	private record Targets(RenderTarget model, RenderTarget composed, RenderTarget lamps, RenderTarget glow, RenderTarget glowSwap) {
		static Targets create(int outputWidth, int outputHeight, int detail) {
			int width = outputWidth * detail;
			int height = outputHeight * detail;
			int glowWidth = Math.max(1, outputWidth / GLOW_SCALE);
			int glowHeight = Math.max(1, outputHeight / GLOW_SCALE);
			return new Targets(new TextureTarget("Tiny Diorama model", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT),
					new TextureTarget("Tiny Diorama composed", width, height, GpuFormat.RGBA16_FLOAT, null),
					new TextureTarget("Tiny Diorama lamps", width, height, GpuFormat.RGBA8_UNORM, null),
					new TextureTarget("Tiny Diorama glow", glowWidth, glowHeight, GpuFormat.RGBA16_FLOAT, null),
					new TextureTarget("Tiny Diorama glow swap", glowWidth, glowHeight, GpuFormat.RGBA16_FLOAT, null));
		}

		boolean fits(int width, int height) {
			return this.model.width == width && this.model.height == height;
		}

		void close() {
			this.model.destroyBuffers();
			this.composed.destroyBuffers();
			this.lamps.destroyBuffers();
			this.glow.destroyBuffers();
			this.glowSwap.destroyBuffers();
		}
	}

	private record ShadowKey(DioramaScene scene, Settings.Light light, boolean figures) {
	}

	/** Everything that changes the picture, apart from animated blocks and the light of the world. */
	private record View(DioramaScene scene, DioramaCamera camera, Vector3f focus, Settings.Light light, Settings.Backdrop backdrop, boolean figures,
			float blur, float sharpArea) {
		static View of(DioramaRenderState state) {
			return new View(state.scene(), state.camera(), state.focus(), Settings.light, Settings.backdrop, Settings.figures, Settings.blur,
					Settings.sharpArea);
		}
	}

	/** How the chosen light looks. */
	private record Studio(Vector3f sun, float shadow, Vector3f shadowColor, Vector3f table, Vector3f back, float brightness, float glow, float litGlow) {
	}

	private static @Nullable GpuTextureView activeLightmap;
	private static @Nullable DioramaRenderer instance;

	private final ProjectionMatrixBuffer shadowProjection = new ProjectionMatrixBuffer("Tiny Diorama shadow");
	private final ProjectionMatrixBuffer viewProjection = new ProjectionMatrixBuffer("Tiny Diorama view");
	private final GpuBuffer sceneInfo = RenderSystem.getDevice().createBuffer(() -> "Tiny Diorama scene info",
			GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, UBO_SIZE);
	private final Lightmap lightmap = new Lightmap();
	private @Nullable Targets targets;
	private @Nullable RenderTarget picture;
	private @Nullable Targets videoTargets;
	private @Nullable RenderTarget videoFrame;
	private @Nullable RenderTarget shadowMap;
	private @Nullable ShadowKey shadowKey;
	private @Nullable View lastView;
	private boolean lastWasSharp;
	private long lastDrawn;

	DioramaRenderer() {
		instance = this;
	}

	public static @Nullable GpuTextureView activeLightmap() {
		return activeLightmap;
	}

	/** Gives the big textures back; called when the photo mode closes. */
	static void release() {
		if (instance != null) {
			instance.releaseTargets();
		}
	}

	private void releaseTargets() {
		if (this.targets != null) {
			this.targets.close();
			this.targets = null;
		}
		if (this.picture != null) {
			this.picture.destroyBuffers();
			this.picture = null;
		}
		this.releaseVideo();
		if (this.shadowMap != null) {
			this.shadowMap.destroyBuffers();
			this.shadowMap = null;
		}
		this.shadowKey = null;
		this.lastView = null;
	}

	private void releaseVideo() {
		if (this.videoTargets != null) {
			this.videoTargets.close();
			this.videoTargets = null;
		}
		if (this.videoFrame != null) {
			this.videoFrame.destroyBuffers();
			this.videoFrame = null;
		}
	}

	@Override
	public Class<DioramaRenderState> getRenderStateClass() {
		return DioramaRenderState.class;
	}

	@Override
	protected String getTextureLabel() {
		return "tiny diorama";
	}

	@Override
	protected boolean textureIsReadyToBlit(DioramaRenderState state) {
		return this.lastWasSharp && !state.photo() && state.video() == null && View.of(state).equals(this.lastView)
				&& Util.getMillis() - this.lastDrawn < (state.scene().isGlobe() ? SNOW_MS : STILL_MS);
	}

	/** The photo mode fills the whole screen, so the world behind it need not be drawn. */
	public static boolean coversWorld() {
		return Minecraft.getInstance().gui.screen() instanceof DioramaScreen;
	}

	@Override
	protected void renderToTexture(DioramaRenderState state, PoseStack pose, SubmitNodeCollector collector) {
		if (state.scene().isClosed()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		int guiScale = mc.getWindow().getGuiScale();
		int width = (state.x1() - state.x0()) * guiScale;
		int height = (state.y1() - state.y0()) * guiScale;
		if (this.picture == null || this.picture.width != width || this.picture.height != height) {
			if (this.picture != null) {
				this.picture.destroyBuffers();
			}
			this.picture = new TextureTarget("Tiny Diorama picture", width, height, GpuFormat.RGBA8_UNORM, null);
		}
		GpuTextureView output = this.picture.getColorTextureView();
		View view = View.of(state);
		this.lastWasSharp = view.equals(this.lastView);
		this.lastView = view;
		this.lastDrawn = Util.getMillis();
		Studio studio = this.setupLight(mc);
		activeLightmap = this.lightmap.getTextureView();
		mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
		try {
			this.renderShadowMap(state.scene(), studio);
			int detail = (long)width * height > 4_000_000L ? 1 : 2;
			if (this.targets == null || !this.targets.fits(width * detail, height * detail)) {
				if (this.targets != null) {
					this.targets.close();
				}
				this.targets = Targets.create(width, height, detail);
			}
			VideoRecorder video = state.video();
			float time = video != null && video.isFilming() ? video.time() : Util.getMillis() % VideoRecorder.LOOP_MS / (float)VideoRecorder.LOOP_MS;
			this.render(state.scene(), state.camera(), state.focus(), time, studio, this.targets, output, width, height,
					this.lastWasSharp ? SAMPLES : SAMPLES_MOVING);
			if (video != null && video.isFilming()) {
				this.film(state.scene(), video, studio);
			} else {
				this.releaseVideo();
			}
			if (state.photo()) {
				this.takePhoto(mc, state, studio, width, height);
			}
		} finally {
			activeLightmap = null;
			mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_3D);
		}
	}

	/** The game keeps the texture it made for us to itself, so the picture is drawn into our own and shown from there. */
	@Override
	protected void blitTexture(DioramaRenderState state, GuiRenderState gui) {
		if (this.picture == null) {
			return;
		}
		gui.addBlitToCurrentLayer(new BlitRenderState(Gpu.GUI,
				TextureSetup.singleTexture(this.picture.getColorTextureView(), RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST)),
				state.pose(), state.x0(), state.y0(), state.x1(), state.y1(), 0.0F, 1.0F, 1.0F, 0.0F, -1, state.scissorArea(), null));
	}

	private void film(DioramaScene scene, VideoRecorder video, Studio studio) {
		if (this.videoTargets == null) {
			int max = RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSize();
			this.videoTargets = Targets.create(video.width, video.height, Math.max(video.width, video.height) * 2 <= max ? 2 : 1);
			this.videoFrame = new TextureTarget("Tiny Diorama video", video.width, video.height, GpuFormat.RGBA8_UNORM, null);
		}
		for (int i = 0; i < VIDEO_FRAMES_AT_ONCE && video.wantsFrame(); i++) {
			this.render(scene, video.camera(), video.focus, video.time(), studio, this.videoTargets, this.videoFrame.getColorTextureView(),
					video.width, video.height, 130);
			video.capture(this.videoFrame.getColorTexture());
		}
	}

	private void takePhoto(Minecraft mc, DioramaRenderState state, Studio studio, int screenWidth, int screenHeight) {
		int max = RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSize();
		int height = Math.max(PHOTO_HEIGHT, screenHeight);
		int width = Math.round((float)height * screenWidth / screenHeight);
		if (Math.max(width, height) > max) {
			height = screenHeight;
			width = screenWidth;
		}
		int detail = Math.max(width, height) * 2 <= max ? 2 : 1;
		Targets big = null;
		RenderTarget photo = null;
		try {
			big = Targets.create(width, height, detail);
			photo = new TextureTarget("Tiny Diorama photo", width, height, GpuFormat.RGBA8_UNORM, null);
			float time = Util.getMillis() % VideoRecorder.LOOP_MS / (float)VideoRecorder.LOOP_MS;
			this.render(state.scene(), state.camera(), state.focus(), time, studio, big, photo.getColorTextureView(), width, height, 260);
			RenderTarget finished = photo;
			String name = "diorama_" + Util.getFilenameFormattedDateTime() + "_" + System.currentTimeMillis() % 1000L + ".png";
			Screenshot.grab(mc.gameDirectory, name, photo, 1, message -> mc.execute(() -> {
				finished.destroyBuffers();
				if (mc.gui.screen() instanceof DioramaScreen screen) {
					screen.showMessage(message);
				}
			}));
		} catch (RuntimeException e) {
			TinyDiorama.LOGGER.error("Could not take the photo", e);
			if (photo != null) {
				photo.destroyBuffers();
			}
			if (mc.gui.screen() instanceof DioramaScreen screen) {
				screen.showMessage(Component.translatable("tiny-diorama.photo_failed"));
			}
		} finally {
			if (big != null) {
				big.close();
			}
		}
	}

	private Studio setupLight(Minecraft mc) {
		LightmapRenderState world = mc.gameRenderer.gameRenderState().lightmapRenderState;
		boolean hasSky = mc.level == null || mc.level.dimensionType().hasSkyLight();
		LightmapRenderState light = new LightmapRenderState();
		light.needsUpdate = true;
		light.blockFactor = 1.4F;
		light.blockLightTint = world.blockLightTint;
		light.ambientColor = world.ambientColor;
		light.brightness = 0.5F;
		Vector3f sun = new Vector3f(0.55F, 1.0F, 0.35F);
		Vector3f shadowColor = new Vector3f(0.42F, 0.46F, 0.6F);
		float shadow = 0.85F;
		float table = 1.0F;
		float brightness = 1.0F;
		float glow = 0.16F;
		float litGlow = 0.0F;
		Vector3f tint = new Vector3f(1.0F);
		switch (Settings.light) {
			case WORLD -> {
				light.skyFactor = hasSky ? world.skyFactor : 1.0F;
				light.skyLightColor = hasSky ? world.skyLightColor : new Vector3f(1.0F);
				float day = Math.clamp((light.skyFactor - 0.2F) / 0.8F, 0.0F, 1.0F);
				shadow = 0.35F + 0.5F * day;
				table = 0.3F + 0.7F * day;
				brightness = 0.5F + 0.5F * day;
				glow = hasSky ? 0.6F - 0.44F * day : 0.45F;
				litGlow = hasSky ? 0.25F * (1.0F - day) : 0.0F;
			}
			case DAY -> light.skyFactor = 1.0F;
			case SUNSET -> {
				light.skyFactor = 0.95F;
				light.skyLightColor = new Vector3f(1.0F, 0.76F, 0.55F);
				sun.set(1.0F, 0.55F, 0.3F);
				shadowColor.set(0.5F, 0.42F, 0.58F);
				tint.set(1.0F, 0.84F, 0.7F);
				table = 0.92F;
				brightness = 0.95F;
				glow = 0.32F;
			}
			case NIGHT -> {
				light.skyFactor = 0.62F;
				light.skyLightColor = new Vector3f(0.5F, 0.62F, 1.0F);
				sun.set(-0.45F, 1.0F, 0.5F);
				shadow = 0.45F;
				tint.set(0.6F, 0.7F, 1.0F);
				table = 0.42F;
				brightness = 0.6F;
				glow = 0.6F;
				litGlow = 0.25F;
			}
		}
		this.lightmap.render(light);

		Vector3f tableColor;
		Vector3f backColor;
		switch (Settings.backdrop) {
			case DARK -> {
				tableColor = new Vector3f(0.23F, 0.23F, 0.26F);
				backColor = new Vector3f(0.11F, 0.11F, 0.13F);
			}
			case SKY -> {
				tableColor = new Vector3f(0.78F, 0.88F, 0.95F);
				backColor = new Vector3f(0.56F, 0.76F, 0.93F);
			}
			case PEACH -> {
				tableColor = new Vector3f(0.98F, 0.84F, 0.74F);
				backColor = new Vector3f(0.96F, 0.7F, 0.6F);
			}
			default -> {
				tableColor = new Vector3f(0.9F, 0.88F, 0.85F);
				backColor = new Vector3f(0.8F, 0.785F, 0.765F);
			}
		}
		tint.mul(table);
		return new Studio(sun.normalize(), shadow, shadowColor, tableColor.mul(tint), backColor.mul(tint), brightness, glow, litGlow);
	}

	private static Matrix4f shadowView(DioramaScene scene, Studio studio) {
		float r = scene.radius();
		Vector3f center = new Vector3f(scene.centerXZ(), scene.centerY(), scene.centerXZ());
		Vector3f eye = new Vector3f(studio.sun).mul(r * 2.0F).add(center);
		return new Matrix4f().lookAt(eye, center, new Vector3f(0.0F, 0.0F, 1.0F));
	}

	/** Depth is reversed as everywhere in the game: near is 1, far is 0. */
	private static Matrix4f shadowProjection(DioramaScene scene) {
		float r = scene.radius();
		return new Matrix4f().setOrtho(-r, r, -r, r, r * 3.0F, r, zeroToOne());
	}

	private static boolean zeroToOne() {
		return RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
	}

	private void renderShadowMap(DioramaScene scene, Studio studio) {
		ShadowKey key = new ShadowKey(scene, Settings.light, Settings.figures);
		if (key.equals(this.shadowKey) && this.shadowMap != null) {
			return;
		}
		if (this.shadowMap == null) {
			int size = Math.min(SHADOW_SIZE, RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSize());
			this.shadowMap = new TextureTarget("Tiny Diorama shadow map", size, size, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
		}
		RenderSystem.setProjectionMatrix(this.shadowProjection.getBuffer(shadowProjection(scene)), ProjectionType.ORTHOGRAPHIC);
		Matrix4fStack modelView = RenderSystem.getModelViewStack();
		modelView.pushMatrix();
		try {
			modelView.set(shadowView(scene, studio));
			DioramaMesh.Draw blocks = scene.mesh.opaque();
			DioramaCamera fromSun = new DioramaCamera(0.0F, 60.0F, scene.radius() * 2.0F, scene.centerXZ(), scene.centerY(), scene.centerXZ());
			try (FeatureRenderDispatcher.PreparedFrame figures = prepareFigures(scene, fromSun);
					RenderPass pass = Gpu.pass("Tiny Diorama shadow map", this.shadowMap.getColorTextureView(), this.shadowMap.getDepthTextureView(), true)) {
				blocks.run(pass);
				RenderSystem.bindDefaultUniforms(pass);
				FeatureRenderDispatcher.renderAllFeatures(pass, figures);
			}
		} finally {
			modelView.popMatrix();
		}
		this.shadowKey = key;
	}

	/** @param time position in the snow loop, from 0 to 1 */
	private void render(DioramaScene scene, DioramaCamera camera, Vector3f focusPoint, float time, Studio studio, Targets into,
			GpuTextureView output, int width, int height, int samples) {
		float radius = scene.radius();
		Vector3f position = camera.position();
		Vector3f direction = camera.toModel(0.0F, 0.0F, -1.0F);
		float toCenter = new Vector3f(scene.centerXZ(), scene.centerY(), scene.centerXZ()).sub(position).dot(direction);
		float near = Math.max(0.5F, toCenter - radius * 1.3F);
		float far = Math.max(near + 1.0F, toCenter + radius * 12.0F);
		Matrix4f projection = new Matrix4f().setPerspective(DioramaCamera.FOV, (float)width / height, far, near, zeroToOne());
		Matrix4f view = camera.view();
		Matrix4f viewProjection = new Matrix4f(projection).mul(view);
		float size = scene.world.size;
		float focus = new Vector3f(focusPoint).sub(position).dot(direction);
		// About half a block wide, but neither invisible from afar nor all over the picture up close.
		float block = height / (2.0F * camera.distance() * (float)Math.tan(DioramaCamera.FOV / 2.0F));
		float glowWidth = Math.clamp(block * 0.5F, height * 0.004F, height * 0.025F) / GLOW_SCALE;

		try (MemoryStack stack = MemoryStack.stackPush()) {
			Std140Builder info = Std140Builder.onStack(stack, UBO_SIZE)
					.putMat4f(viewProjection)
					.putMat4f(new Matrix4f(viewProjection).invert())
					.putMat4f(shadowProjection(scene).mul(shadowView(scene, studio)))
					.putVec4(position.x, position.y, position.z, zeroToOne() ? 1.0F : 0.0F)
					.putVec4(direction.x, direction.y, direction.z, -scene.standHeight)
					.putVec4(studio.sun.x, studio.sun.y, studio.sun.z, studio.shadow)
					.putVec4(studio.table.x, studio.table.y, studio.table.z, 1.0F)
					.putVec4(studio.back.x, studio.back.y, studio.back.z, 1.0F)
					.putVec4(studio.shadowColor.x, studio.shadowColor.y, studio.shadowColor.z, 1.0F)
					.putVec4(scene.centerXZ(), scene.centerY(), scene.centerXZ(), radius)
					.putVec4(focus, Settings.sharpArea * size * 0.6F, size * 0.55F, Settings.blur * height * 0.028F)
					.putVec4(samples, 1.22F, radius * 2.0F, 0.14F)
					.putVec4(1.0F / width, 1.0F / height, 0.0F, 0.0F)
					.putVec4(scene.globeY, scene.globeRadius, time, scene.isGlobe() ? 1.0F : 0.0F)
					.putVec4(studio.glow, studio.litGlow, glowWidth, studio.brightness);
			RenderSystem.getDevice().createCommandEncoder().writeToBuffer(this.sceneInfo.slice(), info.get());
		}

		RenderTarget model = into.model;
		try (RenderPass pass = Gpu.pass("Tiny Diorama backdrop", model.getColorTextureView(), model.getDepthTextureView(), true)) {
			Gpu.setPipeline(pass, BACKDROP);
			pass.setUniform("SceneInfo", this.sceneInfo);
			pass.draw(3, 1, 0, 0);
		}

		RenderSystem.setProjectionMatrix(this.viewProjection.getBuffer(projection), ProjectionType.PERSPECTIVE);
		Matrix4fStack modelView = RenderSystem.getModelViewStack();
		modelView.pushMatrix();
		try {
			modelView.set(view);
			DioramaMesh.Draw blocks = scene.mesh.opaque();
			DioramaMesh.Draw glass = scene.mesh.translucent(new Vector3f(direction).negate());
			try (FeatureRenderDispatcher.PreparedFrame figures = prepareFigures(scene, camera);
					RenderPass pass = Gpu.pass("Tiny Diorama model", model.getColorTextureView(), model.getDepthTextureView(), false)) {
				blocks.run(pass);
				RenderSystem.bindDefaultUniforms(pass);
				FeatureRenderDispatcher.renderAllFeatures(pass, figures);
				glass.run(pass);
			}

			// The lamps once more on their own, hidden by whatever stands in front of them.
			DioramaMesh.Draw lamps = scene.mesh.lamps();
			RenderSystem.getDevice().createCommandEncoder().clearColorTexture(into.lamps.getColorTexture(), new Vector4f());
			try (RenderPass pass = Gpu.pass("Tiny Diorama lamps", into.lamps.getColorTextureView(), model.getDepthTextureView(), false)) {
				lamps.run(pass);
			}
		} finally {
			modelView.popMatrix();
		}
		if (scene.isGlobe()) {
			try (RenderPass pass = Gpu.pass("Tiny Diorama snow", model.getColorTextureView(), model.getDepthTextureView(), false)) {
				Gpu.setPipeline(pass, SNOW);
				pass.setUniform("SceneInfo", this.sceneInfo);
				pass.draw(SNOWFLAKES * 6, 1, 0, 0);
			}
		}

		var samplers = RenderSystem.getSamplerCache();
		try (RenderPass pass = Gpu.pass("Tiny Diorama shadows", into.composed.getColorTextureView(), null, false)) {
			Gpu.setPipeline(pass, COMPOSE);
			pass.setUniform("SceneInfo", this.sceneInfo);
			pass.setUniform("ColorSampler", model.getColorTextureView(), samplers.getClampToEdge(FilterMode.NEAREST));
			pass.setUniform("DepthSampler", model.getDepthTextureView(), samplers.getClampToEdge(FilterMode.NEAREST));
			pass.setUniform("ShadowSampler", this.shadowMap.getDepthTextureView(), samplers.getClampToEdge(FilterMode.NEAREST));
			pass.draw(3, 1, 0, 0);
		}
		this.blend(GLOW_BRIGHT, into.glow, pass -> {
			pass.setUniform("LampSampler", into.lamps.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR));
			pass.setUniform("SceneSampler", into.composed.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR));
		});
		this.blend(GLOW_ACROSS, into.glowSwap,
				pass -> pass.setUniform("GlowSampler", into.glow.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR)));
		this.blend(GLOW_DOWN, into.glow,
				pass -> pass.setUniform("GlowSampler", into.glowSwap.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR)));
		try (RenderPass pass = Gpu.pass("Tiny Diorama lens", output, null, false)) {
			Gpu.setPipeline(pass, LENS);
			pass.setUniform("SceneInfo", this.sceneInfo);
			pass.setUniform("SceneSampler", into.composed.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR));
			pass.setUniform("GlowSampler", into.glow.getColorTextureView(), samplers.getClampToEdge(FilterMode.LINEAR));
			pass.draw(3, 1, 0, 0);
		}
	}

	/** Fills a whole texture from others. */
	private void blend(RenderPipeline pipeline, RenderTarget into, Consumer<RenderPass> textures) {
		try (RenderPass pass = Gpu.pass("Tiny Diorama glow", into.getColorTextureView(), null, false)) {
			Gpu.setPipeline(pass, pipeline);
			pass.setUniform("SceneInfo", this.sceneInfo);
			textures.accept(pass);
			pass.draw(3, 1, 0, 0);
		}
	}

	/** Has to be closed after drawing. */
	private static FeatureRenderDispatcher.PreparedFrame prepareFigures(DioramaScene scene, DioramaCamera camera) {
		Minecraft mc = Minecraft.getInstance();
		Snapshot world = scene.world;
		SubmitNodeStorage storage = new SubmitNodeStorage();
		CameraRenderState cameraState = new CameraRenderState();
		Vector3f position = camera.position();
		cameraState.pos = new Vec3(position.x + world.originX, position.y + world.originY, position.z + world.originZ);
		cameraState.blockPos = BlockPos.containing(cameraState.pos);
		cameraState.orientation.set(camera.rotation().conjugate());
		cameraState.xRot = camera.pitch();
		cameraState.yRot = camera.yaw() + 180.0F;
		cameraState.initialized = true;

		world.blockEntities.removeIf(figure -> {
			PoseStack pose = new PoseStack();
			pose.translate(figure.x(), figure.y(), figure.z());
			try {
				mc.getBlockEntityRenderDispatcher().submit(figure.state(), pose, storage, cameraState);
				return false;
			} catch (RuntimeException e) {
				TinyDiorama.LOGGER.warn("Leaving out the block entity at {}", figure.state().blockPos, e);
				return true;
			}
		});
		if (Settings.figures) {
			world.entities.removeIf(figure -> {
				try {
					mc.getEntityRenderDispatcher().submit(figure.state(), cameraState, figure.x(), figure.y(), figure.z(), new PoseStack(), storage);
					return false;
				} catch (RuntimeException e) {
					TinyDiorama.LOGGER.warn("Leaving out {}", figure.state().entityType, e);
					return true;
				}
			});
		}
		return mc.gameRenderer.featureRenderDispatcher().prepareFrame(storage);
	}

	@Override
	public void close() {
		super.close();
		this.releaseTargets();
		this.shadowProjection.close();
		this.viewProjection.close();
		this.sceneInfo.close();
		this.lightmap.close();
		if (instance == this) {
			instance = null;
		}
	}
}
