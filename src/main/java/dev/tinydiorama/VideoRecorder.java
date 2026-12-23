package dev.tinydiorama;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** Films one full turn around the model. The renderer delivers the frames, a worker thread encodes them. */
final class VideoRecorder {
	static final int FPS = 30;
	static final int FRAMES = 240;
	static final long LOOP_MS = 1000L * FRAMES / FPS;
	private static final int GPU_BUFFERS = 4;
	private static final int HEIGHT = 1080;
	private static final int MAX_WIDTH = 2560;
	/** Frames that may wait in memory at the same time. */
	private static final int MAX_WAITING = 10;
	/** Only one thread: the frames have to stay in order. */
	private static final ExecutorService ENCODER = DioramaScreen.pool("Tiny Diorama video", 1);

	final int width;
	final int height;
	final Vector3f focus;
	private final DioramaCamera start;
	private final Path file;
	private final Path unfinished;
	private final Consumer<@Nullable Path> whenDone;
	private final AtomicInteger waiting = new AtomicInteger();
	private final AtomicBoolean finished = new AtomicBoolean();
	private final Deque<GpuBuffer> freeBuffers = new ArrayDeque<>();
	private volatile int encodedFrames;
	private int buffers;
	private int next;
	/** Belongs to the encoder thread. */
	private @Nullable VideoWriter writer;

	/** @param whenDone called on any thread with the finished file, or null if that failed. Not called after {@link #cancel}. */
	VideoRecorder(DioramaCamera start, Vector3f focus, float aspect, Path file, Consumer<@Nullable Path> whenDone) {
		this.start = start;
		this.focus = focus;
		this.height = HEIGHT;
		this.width = Math.clamp(Math.round(HEIGHT * aspect / 2.0F) * 2, 16, MAX_WIDTH);
		this.file = file;
		// The ending tells the encoders which kind of file to write.
		this.unfinished = file.resolveSibling(file.getFileName().toString().replace(".mp4", "_unfinished.mp4"));
		this.whenDone = whenDone;
	}

	boolean isFilming() {
		return this.next < FRAMES && !this.finished.get();
	}

	boolean wantsFrame() {
		return this.isFilming() && this.waiting.get() < MAX_WAITING && (this.buffers < GPU_BUFFERS || !this.freeBuffers.isEmpty());
	}

	DioramaCamera camera() {
		return new DioramaCamera(this.start.yaw() + 360.0F * this.next / FRAMES, this.start.pitch(), this.start.distance(), this.start.x(), this.start.y(),
				this.start.z());
	}

	/** Position in the endless loop, from 0 to 1. */
	float time() {
		return (float)this.next / FRAMES;
	}

	int percent() {
		return this.encodedFrames * 100 / FRAMES;
	}

	/** Reads the current frame back from the GPU. Render thread. */
	void capture(GpuTexture picture) {
		this.next++;
		this.waiting.incrementAndGet();
		GpuBuffer buffer = this.freeBuffers.poll();
		if (buffer == null) {
			this.buffers++;
			buffer = RenderSystem.getDevice().createBuffer(() -> "Tiny Diorama video frame", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
					(long)this.width * this.height * 4);
		}
		GpuBuffer target = buffer;
		RenderSystem.getDevice().createCommandEncoder().copyTextureToBuffer(picture, target, 0L, 0);
		RenderSystem.queueFencedTask(() -> this.read(target));
	}

	private void read(GpuBuffer buffer) {
		try {
			if (!this.finished.get()) {
				int[] pixels = new int[this.width * this.height];
				try (GpuBufferSlice.MappedView view = buffer.map(true, false)) {
					view.data().asIntBuffer().get(pixels);
				}
				ENCODER.execute(() -> this.encode(pixels));
			}
		} catch (RuntimeException | OutOfMemoryError e) {
			this.fail(e);
		}
		this.freeBuffers.add(buffer);
		if (!this.isFilming()) {
			this.closeBuffers();
		}
	}

	private void closeBuffers() {
		this.freeBuffers.forEach(GpuBuffer::close);
		this.freeBuffers.clear();
	}

	private void encode(int[] pixels) {
		this.waiting.decrementAndGet();
		if (this.finished.get()) {
			return;
		}
		try {
			if (this.writer == null) {
				Files.createDirectories(this.file.getParent());
				this.writer = VideoWriter.open(this.unfinished, this.width, this.height);
			}
			this.writer.add(VideoWriter.toPlanes(pixels, this.width, this.height));
			this.encodedFrames++;
			if (this.encodedFrames == FRAMES) {
				this.writer.finish();
				this.closeWriter();
				if (this.finished.compareAndSet(false, true)) {
					Files.move(this.unfinished, this.file, StandardCopyOption.REPLACE_EXISTING);
					this.whenDone.accept(this.file);
				}
			}
		} catch (IOException | RuntimeException | OutOfMemoryError e) {
			this.fail(e);
		}
	}

	private void closeWriter() {
		if (this.writer != null) {
			this.writer.close();
			this.writer = null;
		}
	}

	/** Encoder thread. */
	private void discard() {
		try {
			this.closeWriter();
			Files.deleteIfExists(this.unfinished);
		} catch (IOException | RuntimeException e) {
			TinyDiorama.LOGGER.warn("Could not remove {}", this.unfinished, e);
		}
	}

	private void fail(Throwable e) {
		if (this.finished.compareAndSet(false, true)) {
			TinyDiorama.LOGGER.error("Could not record the video", e);
			ENCODER.execute(this::discard);
			this.whenDone.accept(null);
		}
	}

	/** Render thread. */
	void cancel() {
		this.finished.set(true);
		this.closeBuffers();
		ENCODER.execute(this::discard);
	}
}
