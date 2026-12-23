package dev.tinydiorama;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** The blocks of a miniature on the GPU. Render thread only. */
final class DioramaMesh implements AutoCloseable {
	private static final int QUADS_PER_DRAW = 65536;
	private static final int MAX_RESORTED_QUADS = 100_000;
	private static final float RESORT_COS = (float)Math.cos(Math.toRadians(4.0));

	private record Layer(GpuBuffer vertices, int quads) {
	}

	private final List<Layer> solid;
	private final List<Layer> cutout;
	private final @Nullable Layer translucent;
	private final List<Layer> lamps;

	private float[] centroids = new float[0];
	private @Nullable GpuBuffer sortedIndices;
	private final Vector3f sortedFor = new Vector3f();
	private boolean closed;

	DioramaMesh(MeshBuilder.Result data) {
		this.solid = upload(data, slice -> slice.layers.get(ChunkSectionLayer.SOLID), "solid");
		this.cutout = upload(data, slice -> slice.layers.get(ChunkSectionLayer.CUTOUT), "cutout");
		this.lamps = upload(data, slice -> slice.lamps, "lamps");

		// Translucent faces need one common order, so they go into a single buffer.
		try (QuadBuffer merged = new QuadBuffer()) {
			for (MeshBuilder slice : data.slices()) {
				merged.append(slice.layers.get(ChunkSectionLayer.TRANSLUCENT));
			}
			this.translucent = upload(merged, "translucent");
			if (this.translucent != null) {
				this.centroids = centroids(merged);
			}
		}
	}

	private static List<Layer> upload(MeshBuilder.Result data, Function<MeshBuilder, @Nullable QuadBuffer> part, String name) {
		List<Layer> result = new ArrayList<>();
		QuadBuffer batch = new QuadBuffer();
		try {
			for (MeshBuilder slice : data.slices()) {
				batch.append(part.apply(slice));
				if (batch.quads() >= QUADS_PER_DRAW) {
					result.add(upload(batch, name));
					batch.clear();
				}
			}
			if (batch.quads() > 0) {
				result.add(upload(batch, name));
			}
		} finally {
			batch.close();
		}
		return result;
	}

	private static @Nullable Layer upload(@Nullable QuadBuffer quads, String name) {
		ByteBuffer bytes = quads == null ? null : quads.data();
		if (bytes == null) {
			return null;
		}
		return new Layer(RenderSystem.getDevice().createBuffer(() -> "Tiny Diorama " + name, GpuBuffer.USAGE_VERTEX, bytes), quads.quads());
	}

	private static float[] centroids(QuadBuffer quads) {
		ByteBuffer data = quads.data();
		float[] result = new float[quads.quads() * 3];
		for (int quad = 0; quad < quads.quads(); quad++) {
			int first = quad * 4 * QuadBuffer.STRIDE;
			int opposite = first + 2 * QuadBuffer.STRIDE;
			for (int axis = 0; axis < 3; axis++) {
				result[quad * 3 + axis] = (data.getFloat(first + axis * 4) + data.getFloat(opposite + axis * 4)) / 2.0F;
			}
		}
		return result;
	}

	/** Everything that writes to the GPU has to happen before a render pass starts, so drawing takes two steps. */
	interface Draw {
		void run(RenderPass pass);
	}

	Draw opaque() {
		Draw solid = prepare(this.solid, RenderTypes.solidMovingBlock());
		Draw cutout = prepare(this.cutout, RenderTypes.cutoutMovingBlock());
		return pass -> {
			solid.run(pass);
			cutout.run(pass);
		};
	}

	/** Only what gives off light. */
	Draw lamps() {
		return prepare(this.lamps, RenderTypes.cutoutMovingBlock());
	}

	private static Draw prepare(List<Layer> layers, RenderType type) {
		if (layers.isEmpty()) {
			return pass -> { };
		}
		PreparedRenderType prepared = type.prepare();
		RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
		int most = layers.stream().mapToInt(Layer::quads).max().orElse(0);
		GpuBuffer indexBuffer = indices.getBuffer(Math.min(QUADS_PER_DRAW, most) * 6);
		IndexType indexType = indices.type();
		return pass -> {
			for (Layer layer : layers) {
				for (int first = 0; first < layer.quads; first += QUADS_PER_DRAW) {
					int count = Math.min(QUADS_PER_DRAW, layer.quads - first) * 6;
					prepared.drawFromBuffer(info(layer.vertices, indexBuffer, indexType, first * 4, count), pass);
				}
			}
		};
	}

	private static StagedVertexBuffer.ExecuteInfo info(GpuBuffer vertices, GpuBuffer indices, IndexType type, int firstVertex, int count) {
		return new StagedVertexBuffer.ExecuteInfo(vertices, indices, type, firstVertex, 0, count, PrimitiveTopology.QUADS);
	}

	/** @param towardsViewer unit vector in model space pointing at the viewer */
	Draw translucent(Vector3f towardsViewer) {
		if (this.translucent == null) {
			return pass -> { };
		}
		boolean turned = this.translucent.quads <= MAX_RESORTED_QUADS && this.sortedFor.dot(towardsViewer) < RESORT_COS;
		if (this.sortedIndices == null || turned) {
			this.sort(towardsViewer);
		}
		PreparedRenderType prepared = RenderTypes.translucentMovingBlock().prepare();
		return pass -> prepared.drawFromBuffer(info(this.translucent.vertices, this.sortedIndices, IndexType.INT, 0, this.translucent.quads * 6), pass);
	}

	private void sort(Vector3f dir) {
		int quads = this.translucent.quads;
		long[] order = new long[quads];
		for (int i = 0; i < quads; i++) {
			float depth = this.centroids[i * 3] * dir.x + this.centroids[i * 3 + 1] * dir.y + this.centroids[i * 3 + 2] * dir.z;
			order[i] = (long)Math.round(depth * 256.0F) << 32 | i;
		}
		Arrays.sort(order);
		ByteBuffer indices = MemoryUtil.memAlloc(quads * 24);
		try {
			for (long key : order) {
				int v = (int)key * 4;
				indices.putInt(v).putInt(v + 1).putInt(v + 2).putInt(v + 2).putInt(v + 3).putInt(v);
			}
			indices.flip();
			if (this.sortedIndices != null) {
				this.sortedIndices.close();
			}
			this.sortedIndices = RenderSystem.getDevice().createBuffer(() -> "Tiny Diorama indices", GpuBuffer.USAGE_INDEX, indices);
		} finally {
			MemoryUtil.memFree(indices);
		}
		this.sortedFor.set(dir);
	}

	@Override
	public void close() {
		if (this.closed) {
			return;
		}
		this.closed = true;
		this.solid.forEach(layer -> layer.vertices.close());
		this.cutout.forEach(layer -> layer.vertices.close());
		this.lamps.forEach(layer -> layer.vertices.close());
		if (this.translucent != null) {
			this.translucent.vertices.close();
		}
		if (this.sortedIndices != null) {
			this.sortedIndices.close();
		}
	}
}
