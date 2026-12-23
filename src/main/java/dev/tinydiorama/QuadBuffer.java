package dev.tinydiorama;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Growable off-heap buffer in {@link DefaultVertexFormat#BLOCK} layout. Used instead of BufferBuilder because shader mods
 * may change BufferBuilder's vertex format while the level is rendering, and this one is filled on a worker thread.
 */
final class QuadBuffer implements VertexConsumer, AutoCloseable {
	static final int STRIDE = DefaultVertexFormat.BLOCK.getVertexSize();
	private static final int COLOR = DefaultVertexFormat.BLOCK.getElement("Color").offset();
	private static final int UV0 = DefaultVertexFormat.BLOCK.getElement("UV0").offset();
	private static final int UV2 = DefaultVertexFormat.BLOCK.getElement("UV2").offset();

	private long address;
	private long capacity;
	private int vertices;
	private long current;
	/** Added to every position; the fluid renderer only emits section-relative coordinates. */
	float offsetX;
	float offsetY;
	float offsetZ;

	int quads() {
		return this.vertices / 4;
	}

	@Nullable ByteBuffer data() {
		return this.vertices == 0 ? null : MemoryUtil.memByteBuffer(this.address, this.vertices * STRIDE);
	}

	private void reserve(int extraVertices) {
		long needed = ((long)this.vertices + extraVertices) * STRIDE;
		if (needed > this.capacity) {
			long grown = Math.max(needed, Math.max(this.capacity * 2, 1024L * STRIDE));
			this.address = MemoryUtil.nmemReallocChecked(this.address, grown);
			this.capacity = grown;
		}
	}

	void append(@Nullable QuadBuffer other) {
		if (other != null && other.vertices > 0) {
			this.reserve(other.vertices);
			MemoryUtil.memCopy(other.address, this.address + (long)this.vertices * STRIDE, (long)other.vertices * STRIDE);
			this.vertices += other.vertices;
		}
	}

	void clear() {
		this.vertices = 0;
	}

	@Override
	public VertexConsumer addVertex(float x, float y, float z) {
		this.reserve(1);
		this.current = this.address + (long)this.vertices * STRIDE;
		this.vertices++;
		MemoryUtil.memPutFloat(this.current, x + this.offsetX);
		MemoryUtil.memPutFloat(this.current + 4, y + this.offsetY);
		MemoryUtil.memPutFloat(this.current + 8, z + this.offsetZ);
		return this;
	}

	@Override
	public VertexConsumer setColor(int r, int g, int b, int a) {
		MemoryUtil.memPutByte(this.current + COLOR, (byte)r);
		MemoryUtil.memPutByte(this.current + COLOR + 1, (byte)g);
		MemoryUtil.memPutByte(this.current + COLOR + 2, (byte)b);
		MemoryUtil.memPutByte(this.current + COLOR + 3, (byte)a);
		return this;
	}

	@Override
	public VertexConsumer setColor(int color) {
		return this.setColor(ARGB.red(color), ARGB.green(color), ARGB.blue(color), ARGB.alpha(color));
	}

	@Override
	public VertexConsumer setUv(float u, float v) {
		MemoryUtil.memPutFloat(this.current + UV0, u);
		MemoryUtil.memPutFloat(this.current + UV0 + 4, v);
		return this;
	}

	@Override
	public VertexConsumer setUv2(int u, int v) {
		MemoryUtil.memPutShort(this.current + UV2, (short)u);
		MemoryUtil.memPutShort(this.current + UV2 + 2, (short)v);
		return this;
	}

	@Override
	public VertexConsumer setUv1(int u, int v) {
		return this;
	}

	@Override
	public VertexConsumer setUv3(float u, float v) {
		return this;
	}

	@Override
	public VertexConsumer setNormal(float x, float y, float z) {
		return this;
	}

	@Override
	public VertexConsumer setLineWidth(float width) {
		return this;
	}

	@Override
	public void close() {
		if (this.address != 0L) {
			MemoryUtil.nmemFree(this.address);
			this.address = 0L;
			this.capacity = 0L;
			this.vertices = 0;
		}
	}
}
