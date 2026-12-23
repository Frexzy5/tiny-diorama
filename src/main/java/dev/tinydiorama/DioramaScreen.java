package dev.tinydiorama;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** The photo mode: shows the miniature on the whole screen, with a small menu on the left. */
final class DioramaScreen extends Screen {
	private static final int MENU_WIDTH = 130;
	private static final float START_YAW = 215.0F;
	private static final float START_PITCH = 32.0F;
	private static final long INTRO_MS = 900L;
	private static final long REBUILD_DELAY_MS = 150L;
	private static final long MESSAGE_MS = 5000L;
	/** Longer when there is something to click on. */
	private static final long FILE_MESSAGE_MS = 15000L;
	private static final float MIN_ZOOM = 0.2F;
	/** Opens a file or folder outside of the game. Replaced by the tests. */
	static Consumer<Path> opener = path -> defaultHandleClickEvent(new ClickEvent.OpenFile(path.toFile()), Minecraft.getInstance(), null);
	private static final ExecutorService WORKERS = pool("Tiny Diorama worker", Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 6));
	private static final ExecutorService BUILDER = pool("Tiny Diorama builder", 1);

	static ExecutorService pool(String name, int threads) {
		ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 10L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
			Thread thread = new Thread(task, name);
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
		pool.allowCoreThreadTimeOut(true);
		return pool;
	}

	/** Counts up with every build, so that outdated ones stop early. */
	private final AtomicInteger build = new AtomicInteger();
	private @Nullable DioramaScene scene;
	private @Nullable String problem;
	private boolean building;
	private long rebuildAt;
	private float heightFraction = 1.0F;
	/** How far the cut-out was moved away from the player, in blocks. */
	private int shiftX;
	private int shiftZ;
	/** Moved again while the last move was still being built. */
	private boolean movedMeanwhile;

	private float yaw = START_YAW;
	private float pitch = START_PITCH;
	private float zoom = 1.0F;
	private float targetX;
	private float targetY;
	private float targetZ;
	private float focusX;
	private float focusY;
	private float focusZ;
	private long introStart;

	private boolean menuHidden;
	private boolean photoRequested;
	private @Nullable VideoRecorder video;
	private boolean wasFilming;
	private int dragButton = -1;
	private double dragged;
	private @Nullable Component message;
	private long messageUntil;
	/** The photo or video the message is about. */
	private @Nullable Path messageFile;

	DioramaScreen() {
		super(Component.translatable("tiny-diorama.title"));
	}

	@Override
	protected void init() {
		int x = 8;
		int y = 8;
		int step = Math.min(22, Math.max(16, (this.height - 30) / 11));
		int h = Math.min(20, step - 1);
		int index = 0;
		for (int i = 0; i < Settings.SIZES.length; i++) {
			if (Settings.SIZES[i] <= Settings.size) {
				index = i;
			}
		}
		int last = Settings.SIZES.length - 1;
		this.addSlider(x, y, h, (double)index / last, v -> Component.translatable("tiny-diorama.size", Settings.SIZES[(int)Math.round(v * last)]), v -> {
			int size = Settings.SIZES[(int)Math.round(v * last)];
			if (size != Settings.size) {
				Settings.size = size;
				this.rebuildSoon();
			}
		});
		this.addSlider(x, y += step, h, (this.heightFraction - 0.1F) / 0.9F,
				v -> Component.translatable("tiny-diorama.height", Math.round(10.0 + v * 90.0)), v -> {
					this.heightFraction = (float)(0.1 + v * 0.9);
					this.rebuildSoon();
				});
		this.addSlider(x, y += step, h, Settings.blur, v -> Component.translatable("tiny-diorama.blur", Math.round(v * 100.0)), v -> Settings.blur = (float)v);
		this.addSlider(x, y += step, h, Settings.sharpArea, v -> Component.translatable("tiny-diorama.depth", Math.round(v * 100.0)),
				v -> Settings.sharpArea = (float)v);
		this.addRenderableWidget(CycleButton.<Settings.Shape>builder(v -> name("shape", v), Settings.shape).withValues(Settings.Shape.values())
				.create(x, y += step, MENU_WIDTH, h, Component.translatable("tiny-diorama.shape"), (button, value) -> {
					Settings.shape = value;
					this.rebuild();
				}));
		this.addRenderableWidget(CycleButton.<Settings.Light>builder(v -> name("light", v), Settings.light).withValues(Settings.Light.values())
				.create(x, y += step, MENU_WIDTH, h, Component.translatable("tiny-diorama.light"), (button, value) -> Settings.light = value));
		this.addRenderableWidget(CycleButton.<Settings.Backdrop>builder(v -> name("backdrop", v), Settings.backdrop).withValues(Settings.Backdrop.values())
				.create(x, y += step, MENU_WIDTH, h, Component.translatable("tiny-diorama.backdrop"), (button, value) -> Settings.backdrop = value));
		this.addRenderableWidget(CycleButton.onOffBuilder(Settings.figures)
				.create(x, y += step, MENU_WIDTH, h, Component.translatable("tiny-diorama.figures"), (button, value) -> Settings.figures = value));
		this.addRenderableWidget(Button.builder(Component.translatable("tiny-diorama.photo"), b -> this.photoRequested = this.scene != null)
				.bounds(x, y += step, MENU_WIDTH / 2 - 1, h).build());
		this.addRenderableWidget(Button.builder(Component.translatable("tiny-diorama.video"), b -> this.startVideo())
				.bounds(x + MENU_WIDTH / 2 + 1, y, MENU_WIDTH / 2 - 1, h).build());
		this.addRenderableWidget(Button.builder(Component.translatable("tiny-diorama.reset"), b -> this.resetView())
				.bounds(x, y += step, MENU_WIDTH / 2 - 1, h).build());
		this.addRenderableWidget(Button.builder(Component.translatable("tiny-diorama.done"), b -> this.onClose())
				.bounds(x + MENU_WIDTH / 2 + 1, y, MENU_WIDTH / 2 - 1, h).build());
		this.updateMenu();
		if (this.scene == null && !this.building) {
			this.rebuild();
		}
	}

	private static Component name(String group, Enum<?> value) {
		return Component.translatable("tiny-diorama." + group + "." + value.name().toLowerCase(java.util.Locale.ROOT));
	}

	private void addSlider(int x, int y, int h, double start, DoubleFunction<Component> text, DoubleConsumer change) {
		this.addRenderableWidget(new AbstractSliderButton(x, y, MENU_WIDTH, h, text.apply(start), start) {
			@Override
			protected void updateMessage() {
				this.setMessage(text.apply(this.value));
			}

			@Override
			protected void applyValue() {
				change.accept(this.value);
			}
		});
	}

	private void updateMenu() {
		boolean filming = this.isFilming();
		this.children().forEach(child -> {
			if (child instanceof AbstractWidget widget) {
				widget.visible = !this.menuHidden;
				widget.active = !filming;
			}
		});
	}

	void showMessage(Component text) {
		this.messageFile = text.visit((style, part) -> style.getClickEvent() instanceof ClickEvent.OpenFile open
				? Optional.of(open.file().toPath().toAbsolutePath().normalize()) : Optional.<Path>empty(), Style.EMPTY).orElse(null);
		this.message = this.messageFile == null ? text : text.copy().append(" ").append(Component.translatable("tiny-diorama.click"));
		this.messageUntil = Util.getMillis() + (this.messageFile == null ? MESSAGE_MS : FILE_MESSAGE_MS);
	}

	/** Where the game puts its screenshots; videos go there as well. */
	private Path folder() {
		return this.minecraft.gameDirectory.toPath().resolve("screenshots").toAbsolutePath().normalize();
	}

	/** The second line of the message. The end of a long path says more than its start. */
	private Component folderLine() {
		String path = this.messageFile.getParent().toString();
		int room = this.width - 20 - this.font.width(Component.translatable("tiny-diorama.folder", "..."));
		if (this.font.width(path) > room) {
			path = "..." + this.font.plainSubstrByWidth(path, room, true);
		}
		return Component.translatable("tiny-diorama.folder", Component.literal(path).withStyle(ChatFormatting.UNDERLINE));
	}

	private void drawLine(GuiGraphicsExtractor graphics, Component text, int y) {
		int width = this.font.width(text);
		graphics.textWithBackdrop(this.font, text, (this.width - width) / 2, y, width, 0xFFFFFFFF);
	}

	private boolean isOver(Component text, int y, double mouseX, double mouseY) {
		return Math.abs(mouseX - this.width / 2.0) <= this.font.width(text) / 2.0 + 2.0 && mouseY >= y - 2 && mouseY < y + this.font.lineHeight + 1;
	}

	/** Opens the photo or video, or the folder it is in. */
	private boolean clickMessage(double mouseX, double mouseY) {
		if (this.message == null || this.messageFile == null || this.video != null || Util.getMillis() >= this.messageUntil) {
			return false;
		}
		if (this.isOver(this.message, this.height - 42, mouseX, mouseY)) {
			opener.accept(this.messageFile);
			return true;
		}
		if (this.isOver(this.folderLine(), this.height - 28, mouseX, mouseY)) {
			opener.accept(this.messageFile.getParent());
			return true;
		}
		return false;
	}

	private boolean isFilming() {
		return this.video != null && this.video.isFilming();
	}

	private void startVideo() {
		if (this.scene == null || this.video != null || this.building || this.rebuildAt != 0L) {
			return;
		}
		Path file = this.folder().resolve("diorama_" + Util.getFilenameFormattedDateTime() + ".mp4");
		this.introStart = 0L;
		this.message = null;
		this.video = new VideoRecorder(this.camera(), this.focus(), (float)this.width / this.height, file,
				saved -> this.minecraft.execute(() -> this.videoDone(saved)));
		this.updateMenu();
	}

	private void videoDone(@Nullable Path saved) {
		this.video = null;
		this.updateMenu();
		Component text = saved == null ? Component.translatable("tiny-diorama.video_failed")
				: Component.translatable("tiny-diorama.video_saved", Component.literal(saved.getFileName().toString()).withStyle(ChatFormatting.UNDERLINE)
						.withStyle(style -> style.withClickEvent(new ClickEvent.OpenFile(saved.toAbsolutePath().toFile()))));
		if (this.minecraft.gui.screen() == this) {
			this.showMessage(text);
		} else if (this.minecraft.player != null) {
			this.minecraft.player.sendSystemMessage(text);
		}
	}

	private Vector3f focus() {
		return new Vector3f(this.focusX, this.focusY, this.focusZ);
	}

	/** Moves the cut-out over the land, as seen from the camera. */
	private void moveCutout(int right, int away) {
		float angle = (float)Math.toRadians(this.yaw);
		float x = right * Mth.cos(angle) + away * Mth.sin(angle);
		float z = right * Mth.sin(angle) - away * Mth.cos(angle);
		int step = Math.max(1, Settings.size / 16);
		int limit = Math.max(0, this.minecraft.options.getEffectiveRenderDistance() * 16 - Settings.size / 2);
		if (Snapshot.onServer.getAsBoolean() && this.scene != null && this.scene.world.cave) {
			// Under a roof only the surroundings of the player are known, so the player stays in the picture.
			limit = Math.min(limit, Settings.size / 3);
		}
		if (Math.abs(x) > Math.abs(z)) {
			this.shiftX = Math.clamp(this.shiftX + (x > 0.0F ? step : -step), -limit, limit);
		} else {
			this.shiftZ = Math.clamp(this.shiftZ + (z > 0.0F ? step : -step), -limit, limit);
		}
		if (this.building) {
			this.movedMeanwhile = true;
		} else {
			this.rebuild();
		}
	}

	private void rebuildSoon() {
		this.rebuildAt = Util.getMillis() + REBUILD_DELAY_MS;
	}

	private void rebuild() {
		this.rebuildAt = 0L;
		this.movedMeanwhile = false;
		if (this.minecraft.level == null || this.minecraft.player == null) {
			return;
		}
		int id = this.build.incrementAndGet();
		Settings.Shape shape = Settings.shape;
		this.building = true;
		this.problem = null;
		long start = Util.getMillis();
		Snapshot world;
		try {
			world = new Snapshot(this.minecraft.level, this.minecraft.player, Settings.size, shape != Settings.Shape.SQUARE, this.heightFraction,
					this.shiftX, this.shiftZ);
		} catch (RuntimeException e) {
			TinyDiorama.LOGGER.error("Could not copy the surroundings", e);
			this.building = false;
			this.problem = "failed";
			return;
		}
		long copied = Util.getMillis();
		BUILDER.execute(() -> {
			if (this.build.get() != id) {
				return;
			}
			MeshBuilder.Result result = null;
			try {
				result = MeshBuilder.buildAll(world, shape, WORKERS, () -> this.build.get() != id);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (RuntimeException e) {
				TinyDiorama.LOGGER.error("Could not build the miniature", e);
			}
			MeshBuilder.Result finished = result;
			this.minecraft.execute(() -> this.finish(id, world, shape, finished, start, copied));
		});
	}

	private void finish(int id, Snapshot world, Settings.Shape shape, MeshBuilder.@Nullable Result result, long start, long copied) {
		try (result) {
			if (this.build.get() != id) {
				return;
			}
			this.building = false;
			if (result == null || result.tooLarge() || result.empty()) {
				this.problem = result == null ? "failed" : result.tooLarge() ? "too_large" : "empty";
				this.closeScene();
				return;
			}
			boolean first = this.scene == null;
			// While moving over the land, the camera stays where it is.
			boolean sameView = !first && this.scene.world.size == world.size && this.scene.shape == shape
					&& (this.scene.world.shiftX != world.shiftX || this.scene.world.shiftZ != world.shiftZ);
			this.closeScene();
			this.scene = new DioramaScene(world, result, shape);
			this.resetFocus();
			if (!sameView) {
				this.resetTarget();
			}
			if (first) {
				this.introStart = Util.getMillis();
			}
			if (this.movedMeanwhile) {
				this.rebuild();
			}
			TinyDiorama.LOGGER.debug("Miniature of {} blocks: copied in {} ms, ready after {} ms", world.size, copied - start, Util.getMillis() - start);
		}
	}

	private void closeScene() {
		if (this.scene != null) {
			this.scene.close();
			this.scene = null;
		}
	}

	private void resetTarget() {
		this.targetX = this.targetZ = this.scene.centerXZ();
		this.targetY = this.scene.centerY() * (this.scene.isGlobe() ? 1.0F : 0.8F);
	}

	private void resetFocus() {
		this.focusX = this.scene.world.focusX;
		this.focusY = this.scene.world.focusY;
		this.focusZ = this.scene.world.focusZ;
	}

	private void resetView() {
		this.yaw = START_YAW;
		this.pitch = START_PITCH;
		this.zoom = 1.0F;
		if (this.scene != null) {
			this.resetTarget();
			this.resetFocus();
		}
		if (this.shiftX != 0 || this.shiftZ != 0) {
			this.shiftX = this.shiftZ = 0;
			this.rebuild();
		}
	}

	private DioramaCamera camera() {
		if (this.isFilming()) {
			return this.video.camera();
		}
		float aspect = (float)this.width / this.height;
		float fit = this.scene.radius() * (this.scene.isGlobe() ? 1.08F : 0.92F) / (float)Math.tan(DioramaCamera.FOV / 2.0F) / Math.min(1.0F, aspect);
		float t = Math.clamp((Util.getMillis() - this.introStart) / (float)INTRO_MS, 0.0F, 1.0F);
		float remaining = (1.0F - t) * (1.0F - t) * (1.0F - t);
		return new DioramaCamera(this.yaw - 50.0F * remaining, this.pitch + (70.0F - this.pitch) * remaining * 0.5F,
				fit / this.zoom * (1.0F + 1.2F * remaining), this.targetX, this.targetY, this.targetZ);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		if (this.rebuildAt != 0L && Util.getMillis() >= this.rebuildAt) {
			this.rebuild();
		}
		graphics.fill(0, 0, this.width, this.height, 0xFF17171A);
		if (this.scene != null) {
			DioramaCamera camera = this.camera();
			graphics.guiRenderState.addPicturesInPictureState(new DioramaRenderState(this.scene, camera, this.focus(), this.photoRequested, this.video,
					this.width, this.height));
			this.photoRequested = false;
			graphics.nextStratum();
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		super.extractRenderState(graphics, mouseX, mouseY, a);
		if (this.scene == null) {
			String key = this.problem != null ? this.problem : "building";
			graphics.centeredText(this.font, Component.translatable("tiny-diorama." + key), this.width / 2, this.height / 2 - 4, 0xFFFFFFFF);
		}
		if (this.video != null) {
			boolean filming = this.video.isFilming();
			if (!filming && this.wasFilming) {
				this.updateMenu();
			}
			this.wasFilming = filming;
			Component progress = Component.translatable(filming ? "tiny-diorama.filming" : "tiny-diorama.encoding", this.video.percent());
			this.drawLine(graphics, progress, this.height - 30);
		} else if (this.message != null && Util.getMillis() < this.messageUntil) {
			if (this.messageFile == null) {
				this.drawLine(graphics, this.message, this.height - 30);
			} else {
				this.drawLine(graphics, this.message, this.height - 42);
				this.drawLine(graphics, this.folderLine(), this.height - 28);
			}
		} else if (!this.menuHidden) {
			Component help = Component.translatable("tiny-diorama.help");
			graphics.text(this.font, help, (this.width - this.font.width(help)) / 2, this.height - 13, 0xFFFFFFFF);
		}
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (this.isFilming()) {
			return true;
		}
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && this.clickMessage(event.x(), event.y())) {
			return true;
		}
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		this.setFocused(null);
		if (this.scene != null && (event.button() == InputConstants.MOUSE_BUTTON_LEFT || event.button() == InputConstants.MOUSE_BUTTON_RIGHT)) {
			this.dragButton = event.button();
			this.dragged = 0.0;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (this.dragButton != event.button() || this.scene == null) {
			return super.mouseDragged(event, dx, dy);
		}
		this.dragged += Math.abs(dx) + Math.abs(dy);
		if (this.dragButton == InputConstants.MOUSE_BUTTON_LEFT) {
			this.yaw = Mth.wrapDegrees(this.yaw + (float)dx * 0.5F);
			this.pitch = Mth.clamp(this.pitch + (float)dy * 0.5F, 3.0F, 89.0F);
		} else {
			DioramaCamera camera = this.camera();
			float blocksPerPixel = 2.0F * camera.distance() * (float)Math.tan(DioramaCamera.FOV / 2.0F) / this.height;
			Vector3f move = camera.toModel(-(float)dx * blocksPerPixel, (float)dy * blocksPerPixel, 0.0F);
			float limit = this.scene.world.size;
			this.targetX = Mth.clamp(this.targetX + move.x, 0.0F, limit);
			this.targetY = Mth.clamp(this.targetY + move.y, 0.0F, this.scene.world.height);
			this.targetZ = Mth.clamp(this.targetZ + move.z, 0.0F, limit);
		}
		return true;
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (this.dragButton == event.button()) {
			this.dragButton = -1;
			if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && this.dragged < 3.0 && this.scene != null) {
				this.focusAt(event.x(), event.y());
			}
			return true;
		}
		return super.mouseReleased(event);
	}

	private void focusAt(double mouseX, double mouseY) {
		DioramaCamera camera = this.camera();
		float half = (float)Math.tan(DioramaCamera.FOV / 2.0F);
		float x = (float)(mouseX / this.width * 2.0 - 1.0) * half * this.width / this.height;
		float y = (float)(1.0 - mouseY / this.height * 2.0) * half;
		Vector3f dir = camera.toModel(x, y, -1.0F).normalize();
		Vector3f from = camera.position();
		float reach = this.scene.radius() * 2.0F;
		float hit = this.scene.world.pick(from.x, from.y, from.z, dir.x, dir.y, dir.z, camera.distance() - reach, camera.distance() + reach);
		if (hit >= 0.0F) {
			this.focusX = from.x + dir.x * hit;
			this.focusY = from.y + dir.y * hit;
			this.focusZ = from.z + dir.z * hit;
		}
	}

	@Override
	public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
		if (this.isFilming()) {
			return true;
		}
		if (super.mouseScrolled(x, y, scrollX, scrollY)) {
			return true;
		}
		this.zoom = Mth.clamp(this.zoom * (float)Math.pow(1.15, scrollY), MIN_ZOOM, 12.0F);
		return true;
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (this.isFilming()) {
			if (event.isEscape()) {
				this.video.cancel();
				this.video = null;
				this.updateMenu();
			}
			return true;
		}
		// Before the menu gets them: a slider that was just used would move otherwise.
		if (event.isUp() || event.isDown() || event.isLeft() || event.isRight()) {
			this.moveCutout(event.isRight() ? 1 : event.isLeft() ? -1 : 0, event.isUp() ? 1 : event.isDown() ? -1 : 0);
			return true;
		}
		if (event.key() == InputConstants.KEY_H) {
			this.menuHidden = !this.menuHidden;
			this.updateMenu();
			return true;
		}
		return super.keyPressed(event);
	}

	@Override
	public void removed() {
		this.build.incrementAndGet();
		if (this.isFilming()) {
			this.video.cancel();
			this.video = null;
		}
		this.closeScene();
		DioramaRenderer.release();
		Settings.save();
	}
}
