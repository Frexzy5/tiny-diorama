package dev.tinydiorama;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/** One horizontal slice of the model in main memory. Filled on worker threads, uploaded by {@link DioramaMesh}. */
final class MeshBuilder implements AutoCloseable {
	private static final int MAX_QUADS = 4_000_000;
	private static final int STAND_COLOR = 0xFF3A2A20;
	private static final int STAND_EDGE_COLOR = 0xFF4A372B;
	private static final int ROUND_SEGMENTS = 128;
	/** Weaker blocks, such as brown mushrooms, do not look like lamps. */
	private static final int MIN_LAMP_LIGHT = 5;

	final Map<ChunkSectionLayer, QuadBuffer> layers = new EnumMap<>(ChunkSectionLayer.class);
	/** A second copy of everything that gives off light. */
	final QuadBuffer lamps = new QuadBuffer();

	record Result(List<MeshBuilder> slices, boolean empty, boolean tooLarge) implements AutoCloseable {
		@Override
		public void close() {
			this.slices.forEach(MeshBuilder::close);
		}
	}

	private QuadBuffer layer(ChunkSectionLayer layer) {
		return this.layers.computeIfAbsent(layer, l -> new QuadBuffer());
	}

	private int quads() {
		int quads = this.lamps.quads();
		for (QuadBuffer buffer : this.layers.values()) {
			quads += buffer.quads();
		}
		return quads;
	}

	/** Builds all slices in parallel. The caller has to close the result. */
	static Result buildAll(Snapshot world, Settings.Shape shape, ExecutorService workers, BooleanSupplier cancelled) throws InterruptedException {
		AtomicInteger totalQuads = new AtomicInteger();
		BooleanSupplier stop = () -> cancelled.getAsBoolean() || totalQuads.get() > MAX_QUADS;
		List<MeshBuilder> slices = new ArrayList<>();
		List<Callable<Void>> tasks = new ArrayList<>();
		int thickness = Math.max(1, Math.ceilDiv(16_384, world.size * world.size));
		for (int from = 0; from < world.height; from += thickness) {
			int start = from;
			int end = Math.min(from + thickness, world.height);
			MeshBuilder slice = new MeshBuilder();
			slices.add(slice);
			tasks.add(() -> {
				slice.build(world, start, end, totalQuads, stop);
				return null;
			});
		}
		for (Future<Void> future : workers.invokeAll(tasks)) {
			try {
				future.get();
			} catch (ExecutionException e) {
				slices.forEach(MeshBuilder::close);
				throw new IllegalStateException("Building the miniature failed", e.getCause());
			}
		}
		boolean empty = totalQuads.get() == 0;
		MeshBuilder stand = new MeshBuilder();
		stand.addStand(world.size, shape);
		slices.add(stand);
		return new Result(slices, empty, totalQuads.get() > MAX_QUADS);
	}

	private void build(Snapshot world, int startY, int endY, AtomicInteger totalQuads, BooleanSupplier stop) {
		Minecraft mc = Minecraft.getInstance();
		ModelManager models = mc.getModelManager();
		BlockStateModelSet blockModels = models.getBlockStateModelSet();
		ModelBlockRenderer blockRenderer = new ModelBlockRenderer(true, true, mc.getBlockColors());
		FluidRenderer fluidRenderer = new FluidRenderer(models.getFluidStateModelSet());
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		boolean failed = false;

		BlockModelLighter.enableCaching();
		try {
			for (int y = startY; y < endY; y++) {
				for (int z = 0; z < world.size; z++) {
					if (stop.getAsBoolean()) {
						return;
					}
					int quadsBefore = this.quads();
					for (int x = 0; x < world.size; x++) {
						BlockState state = world.get(x, y, z);
						if (state.isAir()) {
							continue;
						}
						pos.set(x + world.originX, y + world.originY, z + world.originZ);
						try {
							this.addBlock(world, state, pos, blockModels, blockRenderer, fluidRenderer);
						} catch (Exception e) {
							if (!failed) {
								failed = true;
								TinyDiorama.LOGGER.warn("Could not build the model of {}", state, e);
							}
						}
					}
					totalQuads.addAndGet(this.quads() - quadsBefore);
				}
			}
		} finally {
			BlockModelLighter.clearCache();
		}
	}

	private void addBlock(Snapshot world, BlockState state, BlockPos pos, BlockStateModelSet blockModels, ModelBlockRenderer blockRenderer,
			FluidRenderer fluidRenderer) {
		boolean lamp = state.getLightEmission() >= MIN_LAMP_LIGHT;
		FluidState fluid = state.getFluidState();
		if (!fluid.isEmpty()) {
			// Fluids are emitted relative to their chunk section.
			fluidRenderer.tesselate(world, pos, layer -> {
				QuadBuffer buffer = this.layer(layer);
				moveToSection(buffer, world, pos);
				return buffer;
			}, state, fluid);
			for (QuadBuffer buffer : this.layers.values()) {
				buffer.offsetX = buffer.offsetY = buffer.offsetZ = 0.0F;
			}
			if (lamp) {
				moveToSection(this.lamps, world, pos);
				fluidRenderer.tesselate(world, pos, layer -> this.lamps, state, fluid);
				this.lamps.offsetX = this.lamps.offsetY = this.lamps.offsetZ = 0.0F;
			}
		}
		if (state.getRenderShape() == RenderShape.MODEL) {
			blockRenderer.tesselateBlock(
					(x, y, z, quad, instance) -> {
						this.layer(quad.materialInfo().layer()).putBlockBakedQuad(x, y, z, quad, instance);
						if (lamp) {
							this.lamps.putBlockBakedQuad(x, y, z, quad, instance);
						}
					},
					pos.getX() - world.originX, pos.getY() - world.originY, pos.getZ() - world.originZ, world, pos, state, blockModels.get(state),
					state.getSeed(pos));
		}
	}

	private static void moveToSection(QuadBuffer buffer, Snapshot world, BlockPos pos) {
		buffer.offsetX = (pos.getX() & ~15) - world.originX;
		buffer.offsetY = (pos.getY() & ~15) - world.originY;
		buffer.offsetZ = (pos.getZ() & ~15) - world.originZ;
	}

	static float standHeight(int size, Settings.Shape shape) {
		return (1.0F + size * 0.045F) * (shape == Settings.Shape.GLOBE ? 2.4F : 1.0F);
	}

	/** A painted wooden stand with a small step around the edge. */
	private void addStand(int size, Settings.Shape shape) {
		boolean round = shape != Settings.Shape.SQUARE;
		TextureAtlasSprite sprite = Minecraft.getInstance().getModelManager().getBlockStateModelSet()
				.getParticleMaterial(Blocks.SNOW_BLOCK.defaultBlockState()).sprite();
		float u = (sprite.getU0() + sprite.getU1()) / 2.0F;
		float v = (sprite.getV0() + sprite.getV1()) / 2.0F;
		float height = standHeight(size, shape);
		float step = height * 0.3F;
		this.addTier(size, round, 0.35F + size * 0.008F, -step, -0.01F, STAND_EDGE_COLOR, u, v);
		this.addTier(size, round, 0.8F + size * 0.025F, -height, -step, STAND_COLOR, u, v);
	}

	private void addTier(int size, boolean round, float margin, float y0, float y1, int color, float u, float v) {
		QuadBuffer out = this.layer(ChunkSectionLayer.SOLID);
		float c = size / 2.0F;
		int segments = round ? ROUND_SEGMENTS : 4;
		float r = round ? c + margin : (c + margin) * SQRT_2;
		double offset = round ? 0.0 : Math.PI / 4.0;
		for (int i = 0; i < segments; i++) {
			double a0 = offset + Math.PI * 2.0 * i / segments;
			double a1 = offset + Math.PI * 2.0 * (i + 1) / segments;
			float x0 = c + r * (float)Math.cos(a0);
			float z0 = c + r * (float)Math.sin(a0);
			float x1 = c + r * (float)Math.cos(a1);
			float z1 = c + r * (float)Math.sin(a1);
			double middle = (a0 + a1) / 2.0;
			float shade = 0.7F + 0.12F * (float)Math.sin(middle + 0.8);
			vertex(out, x0, y1, z0, color, shade, u, v);
			vertex(out, x1, y1, z1, color, shade, u, v);
			vertex(out, x1, y0, z1, color, shade, u, v);
			vertex(out, x0, y0, z0, color, shade, u, v);

			vertex(out, c, y1, c, color, 1.0F, u, v);
			vertex(out, x1, y1, z1, color, 1.0F, u, v);
			vertex(out, x0, y1, z0, color, 1.0F, u, v);
			vertex(out, c, y1, c, color, 1.0F, u, v);
		}
	}

	private static final float SQRT_2 = (float)Math.sqrt(2.0);

	private static void vertex(QuadBuffer out, float x, float y, float z, int color, float shade, float u, float v) {
		out.addVertex(x, y, z).setColor(ARGB.scaleRGB(color, shade)).setUv(u, v).setLight(LightCoordsUtil.FULL_SKY);
	}

	@Override
	public void close() {
		this.layers.values().forEach(QuadBuffer::close);
		this.layers.clear();
		this.lamps.close();
	}
}
