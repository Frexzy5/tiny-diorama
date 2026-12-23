package dev.tinydiorama;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.util.BitSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Keeps the miniature from being an X-ray on servers. Open is what lies under the sky, gets daylight or is connected to the
 * player. Solid blocks that touch nothing open, and closed caves and rooms, are shown as plain ground.
 */
final class HiddenBlocks {
	private static final int REACH_FROM_PLAYER = 32;
	private static final int REACH_FROM_DAYLIGHT = 2;

	private final Snapshot world;
	private final ClientLevel level;
	private final BitSet hidden = new BitSet();
	private final BlockState ground;
	private final BlockState deepGround;

	HiddenBlocks(Snapshot world, ClientLevel level, BlockPos player) {
		this.world = world;
		this.level = level;
		boolean nether = level.dimension() == Level.NETHER;
		boolean end = level.dimension() == Level.END;
		this.ground = (nether ? Blocks.NETHERRACK : end ? Blocks.END_STONE : Blocks.STONE).defaultBlockState();
		this.deepGround = nether || end ? this.ground : Blocks.DEEPSLATE.defaultBlockState();

		int size = world.size;
		int height = world.height;
		// How many steps further one may look from here, plus one; 0 is out of sight.
		short[] open = new short[size * size * height];
		IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
		int px = player.getX() - world.originX;
		int py = player.getY() - world.originY;
		int pz = player.getZ() - world.originZ;
		// Without a sky there is no daylight to go by, but the land is wide open.
		int reach = level.dimensionType().hasSkyLight() ? REACH_FROM_PLAYER : size * 2;
		for (int y = py; y <= py + 1; y++) {
			if (y >= 0 && y < height && world.inside(px, pz) && !world.stored(px, y, pz).isSolidRender()) {
				open[this.index(px, y, pz)] = (short)(reach + 1);
				queue.enqueue(this.index(px, y, pz));
			}
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				if (!world.inside(x, z)) {
					continue;
				}
				// Straight down from the sky, also through deep water where no light arrives.
				boolean fromSky = !level.dimensionType().hasCeiling();
				pos.set(x + world.originX, 0, z + world.originZ);
				for (int y = world.surface(pos.getX(), pos.getZ()); fromSky && y >= world.originY + height; y--) {
					fromSky = !level.getBlockState(pos.setY(y)).isSolidRender();
				}
				for (int y = height - 1; y >= 0; y--) {
					boolean solid = world.stored(x, y, z).isSolidRender();
					fromSky &= !solid;
					if (!solid && (fromSky || world.skyLight(pos.setY(y + world.originY)) > 0)) {
						int i = this.index(x, y, z);
						if (open[i] < REACH_FROM_DAYLIGHT + 1) {
							open[i] = REACH_FROM_DAYLIGHT + 1;
							queue.enqueue(i);
						}
					}
				}
			}
		}
		while (!queue.isEmpty()) {
			int i = queue.dequeueInt();
			int left = open[i] - 1;
			if (left < 1) {
				continue;
			}
			int y = i % height;
			int z = i / height % size;
			int x = i / height / size;
			for (Direction side : Direction.values()) {
				int nx = x + side.getStepX();
				int ny = y + side.getStepY();
				int nz = z + side.getStepZ();
				if (ny < 0 || ny >= height || !world.inside(nx, nz)) {
					continue;
				}
				int n = this.index(nx, ny, nz);
				if (open[n] < left && !world.stored(nx, ny, nz).isSolidRender()) {
					open[n] = (short)left;
					queue.enqueue(n);
				}
			}
		}

		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				for (int y = 0; y < height && world.inside(x, z); y++) {
					int i = this.index(x, y, z);
					if (open[i] == 0 && !(world.stored(x, y, z).isSolidRender() && this.touchesOpen(open, x, y, z, pos))) {
						this.hidden.set(i);
					}
				}
			}
		}
	}

	private boolean touchesOpen(short[] open, int x, int y, int z, BlockPos.MutableBlockPos pos) {
		for (Direction side : Direction.values()) {
			int nx = x + side.getStepX();
			int ny = y + side.getStepY();
			int nz = z + side.getStepZ();
			if (ny >= 0 && ny < this.world.height && this.world.inside(nx, nz)) {
				if (open[this.index(nx, ny, nz)] > 0) {
					return true;
				}
			} else {
				// Just outside of the cut-out, such as the front of a house that was cut off there.
				pos.set(nx + this.world.originX, ny + this.world.originY, nz + this.world.originZ);
				if (this.level.getBrightness(LightLayer.SKY, pos) > 0 && !this.level.getBlockState(pos).isSolidRender()) {
					return true;
				}
			}
		}
		return false;
	}

	private int index(int x, int y, int z) {
		return (x * this.world.size + z) * this.world.height + y;
	}

	/** In model coordinates, inside of the cut-out. */
	boolean contains(int x, int y, int z) {
		return this.hidden.get(this.index(x, y, z));
	}

	/** Layers of earth may stay. All kinds of stone become the same one, or a filled cave would stand out between them. */
	BlockState replace(BlockState state, int worldY) {
		if (state.isSolidRender() && (state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA))) {
			return state;
		}
		return worldY < 0 ? this.deepGround : this.ground;
	}
}
