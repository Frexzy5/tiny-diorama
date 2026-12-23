package dev.tinydiorama;

/** A finished miniature: its blocks on the GPU plus the snapshot with the figures. */
final class DioramaScene implements AutoCloseable {
	final Snapshot world;
	final DioramaMesh mesh;
	final Settings.Shape shape;
	final float standHeight;
	/** The glass ball of a snow globe; the model fits into it. */
	final float globeY;
	final float globeRadius;
	private boolean closed;

	DioramaScene(Snapshot world, MeshBuilder.Result data, Settings.Shape shape) {
		this.shape = shape;
		this.world = world;
		this.mesh = new DioramaMesh(data);
		this.standHeight = MeshBuilder.standHeight(world.size, shape);
		float r = world.size / 2.0F;
		this.globeY = Math.max(world.height * 0.5F, r * 0.4F);
		this.globeRadius = 1.02F * (float)Math.sqrt(r * r + this.globeY * this.globeY);
	}

	/** Radius of a sphere around the center that holds the whole model. */
	float radius() {
		float up = this.top() + this.standHeight;
		if (this.isGlobe()) {
			return (float)Math.sqrt(this.globeRadius * this.globeRadius * 4.0F + up * up) / 2.0F;
		}
		float side = this.world.size * 1.06F + 2.0F;
		return (float)Math.sqrt(side * side * 2.0F + up * up) / 2.0F;
	}

	boolean isGlobe() {
		return this.shape == Settings.Shape.GLOBE;
	}

	private float top() {
		return this.isGlobe() ? this.globeY + this.globeRadius : this.world.height;
	}

	float centerXZ() {
		return this.world.size / 2.0F;
	}

	float centerY() {
		return (this.top() - this.standHeight) / 2.0F;
	}

	boolean isClosed() {
		return this.closed;
	}

	@Override
	public void close() {
		this.closed = true;
		this.mesh.close();
	}
}
