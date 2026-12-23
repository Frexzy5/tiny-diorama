package dev.tinydiorama;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Hands the frames to an installed ffmpeg. */
final class FfmpegVideoWriter implements VideoWriter {
	private final Process process;
	private final OutputStream input;

	FfmpegVideoWriter(Path file, int width, int height) throws IOException {
		this.process = new ProcessBuilder(find().toString(), "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "nv12",
				"-s", width + "x" + height, "-r", Integer.toString(VideoRecorder.FPS), "-i", "-",
				"-c:v", "libx264", "-crf", "20", "-maxrate", Integer.toString(BITS_PER_SECOND), "-bufsize", Integer.toString(BITS_PER_SECOND),
				"-pix_fmt", "yuv420p", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv",
				"-movflags", "+faststart", file.toAbsolutePath().toString())
				.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
		this.input = this.process.getOutputStream();
	}

	/** Only from the search path, never from the game folder. */
	private static Path find() throws IOException {
		String name = File.separatorChar == '\\' ? "ffmpeg.exe" : "ffmpeg";
		String path = System.getenv("PATH");
		for (String dir : (path == null ? "" : path).split(File.pathSeparator)) {
			try {
				Path candidate = Path.of(dir, name);
				if (candidate.isAbsolute() && Files.isExecutable(candidate)) {
					return candidate;
				}
			} catch (java.nio.file.InvalidPathException e) {
				// Not a usable entry.
			}
		}
		throw new IOException("ffmpeg is not installed");
	}

	@Override
	public void add(byte[] planes) throws IOException {
		this.input.write(planes);
	}

	@Override
	public void finish() throws IOException {
		this.input.close();
		try {
			if (!this.process.waitFor(60, TimeUnit.SECONDS) || this.process.exitValue() != 0) {
				throw new IOException("ffmpeg could not write the video");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException(e);
		}
	}

	@Override
	public void close() {
		if (this.process.isAlive()) {
			this.process.destroyForcibly();
			try {
				this.process.waitFor(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
