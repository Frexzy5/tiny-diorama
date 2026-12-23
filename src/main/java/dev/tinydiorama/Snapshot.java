package dev.tinydiorama;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Frozen copy of the blocks, light and figures around the player. Taken on the render thread, then read by the mesh workers.
 * Everything outside of the cut-out counts as brightly lit air, so the cut faces are drawn and lit.
 */
final class Snapshot implements BlockAndTintGetter {
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	/** Never drawn; hides the faces that lie on the stand. */
	private static final BlockState FLOOR = Blocks.BEDROCK.defaultBlockState();
	private static final int MAX_BLOCK_ENTITIES = 3000;
	private static final int MAX_ENTITIES = 500;

	record BlockEntityFigure(BlockEntityRenderState state, float x, float y, float z) {
	}

	record EntityFigure(EntityRenderState state, float x, float y, float z) {
	}

	/** The own world is always shown as it is. Replaced by the tests. */
	static BooleanSupplier onServer = () -> !Minecraft.getInstance().hasSingleplayerServer();

	private final ClientLevel level;
	private final int minY;
	private final boolean round;
	final boolean cave;
	private final int secX;
	private final int secY;
	private final int secZ;
	private final int secCountX;
	private final int secCountY;
	private final int secCountZ;
	private final @Nullable PalettedContainer<BlockState>[] blocks;
	private final @Nullable DataLayer[] blockLight;
	private final @Nullable DataLayer[] skyLight;
	/** Highest non-air block per column. Whatever lies above is open to the sky once the cut-out is taken. */
	private final int[] columnTop;
	/** On servers: what is out of sight in the real world and must not be revealed by cutting the land open. */
	private final @Nullable HiddenBlocks hidden;

	/** How far the cut-out was moved away from the player. */
	final int shiftX;
	final int shiftZ;
	final int originX;
	final int originY;
	final int originZ;
	final int size;
	final int height;
	/** What is in focus first: the player, or the middle once the cut-out was moved. */
	final float focusX;
	final float focusY;
	final float focusZ;
	final List<BlockEntityFigure> blockEntities = new ArrayList<>();
	final List<EntityFigure> entities = new ArrayList<>();

	@SuppressWarnings("unchecked")
	Snapshot(ClientLevel level, LocalPlayer player, int size, boolean round, float heightFraction, int shiftX, int shiftZ) {
		this.level = level;
		this.size = size;
		this.round = round;
		this.minY = level.getMinY();
		this.shiftX = shiftX;
		this.shiftZ = shiftZ;
		boolean shifted = shiftX != 0 || shiftZ != 0;
		int centerX = player.getBlockX() + shiftX;
		int centerZ = player.getBlockZ() + shiftZ;
		this.originX = centerX - size / 2;
		this.originZ = centerZ - size / 2;

		int playerY = player.getBlockY();
		int surface = this.surface(player.getBlockX(), player.getBlockZ());
		boolean underRoof = level.dimensionType().hasCeiling()
				|| surface > playerY + 12 && level.getBrightness(LightLayer.SKY, BlockPos.containing(player.getEyePosition())) == 0;
		this.cave = underRoof;
		int bottom;
		int top;
		if (underRoof) {
			// Take off the ceiling so that one can look inside.
			bottom = playerY - 6;
			top = this.ceiling(player.getBlockX(), playerY, player.getBlockZ(), Math.max(8, size / 2));
		} else {
			int[] heights = new int[size * size];
			int count = 0;
			int highest = this.minY;
			for (int x = 0; x < size; x++) {
				for (int z = 0; z < size; z++) {
					int y = this.surface(this.originX + x, this.originZ + z);
					if (y > this.minY && this.inside(x, z)) {
						heights[count++] = y;
						highest = Math.max(highest, y);
					}
				}
			}
			Arrays.sort(heights, 0, count);
			int centerSurface = this.surface(centerX, centerZ);
			int reference = centerSurface < this.minY ? playerY : Math.min(playerY, centerSurface + 1);
			int lowest = count == 0 ? reference : heights[count / 20];
			if (shifted) {
				// The land over there may be higher than where the player stands.
				reference = Math.max(reference, lowest);
			}
			bottom = Math.max(Math.min(lowest, reference - 1) - 4, reference - Math.max(12, size * 3 / 5));
			top = Math.min(highest + 1, reference + Math.max(24, size));
		}
		bottom = Math.max(bottom, this.minY);
		top = Math.max(top, bottom + 2);
		this.originY = bottom;
		this.height = Math.max(2, Math.round((top - bottom) * heightFraction));

		// One extra block on each side is not needed: outside is air by definition.
		this.secX = this.originX >> 4;
		this.secY = this.originY >> 4;
		this.secZ = this.originZ >> 4;
		this.secCountX = (this.originX + size - 1 >> 4) - this.secX + 1;
		this.secCountY = (this.originY + this.height - 1 >> 4) - this.secY + 1;
		this.secCountZ = (this.originZ + size - 1 >> 4) - this.secZ + 1;
		int sections = this.secCountX * this.secCountY * this.secCountZ;
		this.blocks = new PalettedContainer[sections];
		this.blockLight = new DataLayer[sections];
		this.skyLight = new DataLayer[sections];
		var blockListener = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
		var skyListener = level.getLightEngine().getLayerListener(LightLayer.SKY);
		Vec3 camera = player.getEyePosition();

		for (int cx = 0; cx < this.secCountX; cx++) {
			for (int cz = 0; cz < this.secCountZ; cz++) {
				LevelChunk chunk = this.chunk(this.secX + cx, this.secZ + cz);
				if (chunk == null) {
					continue;
				}
				for (int cy = 0; cy < this.secCountY; cy++) {
					int sectionIndex = chunk.getSectionIndexFromSectionY(this.secY + cy);
					if (sectionIndex < 0 || sectionIndex >= chunk.getSectionsCount()) {
						continue;
					}
					int i = this.sectionIndex(cx, cy, cz);
					var section = chunk.getSection(sectionIndex);
					if (!section.hasOnlyAir()) {
						this.blocks[i] = section.getStates().copy();
					}
					SectionPos pos = SectionPos.of(this.secX + cx, this.secY + cy, this.secZ + cz);
					DataLayer block = blockListener.getDataLayerData(pos);
					DataLayer sky = skyListener.getDataLayerData(pos);
					this.blockLight[i] = block == null || block.isEmpty() ? null : block.copy();
					this.skyLight[i] = sky == null ? null : sky.copy();
				}
				this.addBlockEntities(chunk, camera);
			}
		}

		this.hidden = onServer.getAsBoolean() ? new HiddenBlocks(this, level, player.blockPosition()) : null;
		if (this.hidden != null) {
			this.blockEntities.removeIf(figure -> this.hidden.contains((int)figure.x, (int)figure.y, (int)figure.z));
		}
		this.columnTop = new int[size * size];
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				int y = this.height - 1;
				while (y >= 0 && this.get(x, y, z).isAir()) {
					y--;
				}
				this.columnTop[x * size + z] = y;
			}
		}

		if (shifted) {
			this.focusX = this.focusZ = size / 2.0F;
			this.focusY = Math.max(1.0F, this.columnTop[size / 2 * size + size / 2] + 1.0F);
		} else {
			this.focusX = (float)(player.getX() - this.originX);
			this.focusZ = (float)(player.getZ() - this.originZ);
			this.focusY = (float)Math.clamp(player.getY() + 1.0 - this.originY, 1.0, this.height);
		}
		this.addEntities();
		for (BlockEntityFigure figure : this.blockEntities) {
			figure.state.lightCoords = this.light(figure.state.blockPos);
		}
	}

	private @Nullable LevelChunk chunk(int x, int z) {
		return this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
	}

	int surface(int x, int z) {
		LevelChunk chunk = this.chunk(x >> 4, z >> 4);
		return chunk == null ? this.minY - 1 : chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
	}

	/** The usual height of the ceiling around the player; a single column could be a shaft. */
	private int ceiling(int x, int playerY, int z, int limit) {
		int[] ceilings = new int[11 * 11];
		int count = 0;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int dx = -5; dx <= 5; dx++) {
			for (int dz = -5; dz <= 5; dz++) {
				pos.set(x + dx, playerY + 1, z + dz);
				if (this.level.getBlockState(pos).isSolidRender()) {
					continue;
				}
				while (pos.getY() < playerY + limit && !this.level.getBlockState(pos).isSolidRender()) {
					pos.move(0, 1, 0);
				}
				ceilings[count++] = pos.getY();
			}
		}
		Arrays.sort(ceilings, 0, count);
		return Math.max(playerY + 3, count == 0 ? 0 : ceilings[count / 3]);
	}

	private int sectionIndex(int cx, int cy, int cz) {
		return (cx * this.secCountZ + cz) * this.secCountY + cy;
	}

	/** In model coordinates. */
	boolean inside(int x, int z) {
		if (x < 0 || z < 0 || x >= this.size || z >= this.size) {
			return false;
		}
		if (!this.round) {
			return true;
		}
		float r = this.size / 2.0F;
		return Mth.square(x + 0.5F - r) + Mth.square(z + 0.5F - r) <= r * r;
	}

	private boolean inside(int x, int y, int z) {
		return y >= 0 && y < this.height && this.inside(x, z);
	}

	/** In model coordinates. */
	BlockState get(int x, int y, int z) {
		if (!this.inside(x, y, z)) {
			return y < 0 ? FLOOR : AIR;
		}
		if (this.hidden != null && this.hidden.contains(x, y, z)) {
			return this.hidden.replace(this.stored(x, y, z), y + this.originY);
		}
		return this.stored(x, y, z);
	}

	/** The real block. */
	BlockState stored(int x, int y, int z) {
		int wx = x + this.originX;
		int wy = y + this.originY;
		int wz = z + this.originZ;
		PalettedContainer<BlockState> section = this.blocks[this.sectionIndex((wx >> 4) - this.secX, (wy >> 4) - this.secY, (wz >> 4) - this.secZ)];
		return section == null ? AIR : section.get(wx & 15, wy & 15, wz & 15);
	}

	/** Real sky light, from the copy where there is one. */
	int skyLight(BlockPos pos) {
		DataLayer data = this.skyLight[this.sectionIndex((pos.getX() >> 4) - this.secX, (pos.getY() >> 4) - this.secY, (pos.getZ() >> 4) - this.secZ)];
		return data == null ? this.level.getBrightness(LightLayer.SKY, pos) : data.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
	}

	private void addBlockEntities(LevelChunk chunk, Vec3 camera) {
		for (BlockEntity blockEntity : List.copyOf(chunk.getBlockEntities().values())) {
			BlockPos pos = blockEntity.getBlockPos();
			int x = pos.getX() - this.originX;
			int y = pos.getY() - this.originY;
			int z = pos.getZ() - this.originZ;
			// Beacon beams would reach far out of the picture.
			if (this.blockEntities.size() >= MAX_BLOCK_ENTITIES || !this.inside(x, y, z) || blockEntity instanceof BeaconBlockEntity
					|| !blockEntity.getType().isValid(blockEntity.getBlockState())) {
				continue;
			}
			try {
				BlockEntityRenderState state = extract(blockEntity, camera);
				if (state != null) {
					this.blockEntities.add(new BlockEntityFigure(state, x, y, z));
				}
			} catch (Exception e) {
				TinyDiorama.LOGGER.warn("Leaving out the block entity at {}", pos, e);
			}
		}
	}

	private static <E extends BlockEntity, S extends BlockEntityRenderState> @Nullable S extract(E blockEntity, Vec3 camera) {
		BlockEntityRenderer<E, S> renderer = Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(blockEntity);
		if (renderer == null) {
			return null;
		}
		S state = renderer.createRenderState();
		renderer.extractRenderState(blockEntity, state, 1.0F, camera, null);
		return state;
	}

	private void addEntities() {
		for (Entity entity : this.level.entitiesForRendering()) {
			int x = entity.getBlockX() - this.originX;
			int y = entity.getBlockY() - this.originY;
			int z = entity.getBlockZ() - this.originZ;
			if (this.entities.size() >= MAX_ENTITIES || !this.inside(x, y, z) || entity.isSpectator()
					|| this.hidden != null && this.hidden.contains(x, y, z)) {
				continue;
			}
			try {
				EntityRenderState state = Minecraft.getInstance().getEntityRenderDispatcher().extractEntity(entity, 1.0F);
				if (state.isInvisible) {
					continue;
				}
				state.nameTag = null;
				state.scoreText = null;
				state.outlineColor = EntityRenderState.NO_OUTLINE;
				// The model casts real shadows.
				state.shadowPieces.clear();
				state.lightCoords = LightCoordsUtil.max(state.lightCoords, this.light(BlockPos.containing(entity.getX(), entity.getY() + 0.5, entity.getZ())));
				this.entities.add(new EntityFigure(state, (float)(state.x - this.originX), (float)(state.y - this.originY), (float)(state.z - this.originZ)));
			} catch (Exception e) {
				TinyDiorama.LOGGER.warn("Leaving out {}", entity, e);
			}
		}
	}

	private int light(BlockPos pos) {
		return LightCoordsUtil.pack(this.getBrightness(LightLayer.BLOCK, pos), this.getBrightness(LightLayer.SKY, pos));
	}

	/** Follows a ray through the model. @return the distance to the first visible block, or -1 */
	float pick(float x, float y, float z, float dx, float dy, float dz, float from, float to) {
		for (float t = Math.max(0.0F, from); t < to; t += 0.1F) {
			int bx = Mth.floor(x + dx * t);
			int by = Mth.floor(y + dy * t);
			int bz = Mth.floor(z + dz * t);
			if (by >= 0 && !this.get(bx, by, bz).isAir()) {
				return t;
			}
		}
		return -1.0F;
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return this.get(pos.getX() - this.originX, pos.getY() - this.originY, pos.getZ() - this.originZ);
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return this.getBlockState(pos).getFluidState();
	}

	@Override
	public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
		return null;
	}

	@Override
	public CardinalLighting cardinalLighting() {
		return CardinalLighting.DEFAULT;
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return LevelLightEngine.EMPTY;
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		int x = pos.getX() - this.originX;
		int y = pos.getY() - this.originY;
		int z = pos.getZ() - this.originZ;
		if (!this.inside(x, y, z)) {
			return layer == LightLayer.SKY ? 15 : 0;
		}
		int i = this.sectionIndex((pos.getX() >> 4) - this.secX, (pos.getY() >> 4) - this.secY, (pos.getZ() >> 4) - this.secZ);
		if (layer == LightLayer.BLOCK) {
			DataLayer data = this.blockLight[i];
			return data == null ? 0 : data.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
		}
		if (y > this.columnTop[x * this.size + z]) {
			return 15;
		}
		DataLayer data = this.skyLight[i];
		int light = data == null ? 0 : data.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
		return this.cave ? Math.max(light, 9) : light;
	}

	@Override
	public int getBlockTint(BlockPos pos, ColorResolver resolver) {
		return this.level.getBlockTint(pos, resolver);
	}

	@Override
	public int getHeight() {
		return this.level.getHeight();
	}

	@Override
	public int getMinY() {
		return this.minY;
	}
}
