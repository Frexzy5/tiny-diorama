package dev.tinydiorama;

import java.io.IOException;
import java.nio.file.Path;

/** Turns frames into an MP4 file (H.264). To be used by one thread. */
interface VideoWriter extends AutoCloseable {
	/** Small enough that a whole video can be shared where 10 MB are the limit. */
	int BITS_PER_SECOND = 9_000_000;

	/** @param planes NV12, from top to bottom */
	void add(byte[] planes) throws IOException;

	void finish() throws IOException;

	@Override
	void close();

	/** Windows brings its own encoder; elsewhere, ffmpeg has to be installed. */
	static VideoWriter open(Path file, int width, int height) throws IOException {
		if (System.getProperty("os.name").startsWith("Windows")) {
			try {
				return new WindowsVideoWriter(file, width, height);
			} catch (IOException | RuntimeException | LinkageError e) {
				TinyDiorama.LOGGER.warn("The video encoder of Windows does not work, trying ffmpeg", e);
			}
		}
		return new FfmpegVideoWriter(file, width, height);
	}

	/** Brightness plane plus one with both colour values (NV12), as HD video wants it (BT.709). Rows arrive from bottom to top. */
	static byte[] toPlanes(int[] pixels, int width, int height) {
		byte[] planes = new byte[width * height * 3 / 2];
		for (int y = 0; y < height; y += 2) {
			for (int x = 0; x < width; x += 2) {
				int r = 0;
				int g = 0;
				int b = 0;
				for (int i = 0; i < 4; i++) {
					int px = x + (i & 1);
					int py = y + (i >> 1);
					int color = pixels[(height - 1 - py) * width + px];
					int cr = color & 255;
					int cg = color >> 8 & 255;
					int cb = color >> 16 & 255;
					planes[py * width + px] = (byte)((47 * cr + 157 * cg + 16 * cb + 128 >> 8) + 16);
					r += cr;
					g += cg;
					b += cb;
				}
				int i = width * height + y / 2 * width + x;
				planes[i] = (byte)((-26 * r - 86 * g + 112 * b + 512 >> 10) + 128);
				planes[i + 1] = (byte)((112 * r - 102 * g - 10 * b + 512 >> 10) + 128);
			}
		}
		return planes;
	}
}
