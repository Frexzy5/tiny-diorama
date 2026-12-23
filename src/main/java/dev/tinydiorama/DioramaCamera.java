package dev.tinydiorama;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Looks at a point of the model from a distance, through a long lens as used for photos of small things. */
record DioramaCamera(float yaw, float pitch, float distance, float x, float y, float z) {
	static final float FOV = (float)Math.toRadians(22.0);

	Quaternionf rotation() {
		return new Quaternionf().rotationX((float)Math.toRadians(this.pitch)).rotateY((float)Math.toRadians(this.yaw));
	}

	Matrix4f view() {
		return new Matrix4f().translation(0.0F, 0.0F, -this.distance).rotate(this.rotation()).translate(-this.x, -this.y, -this.z);
	}

	/** From camera to model directions. */
	Vector3f toModel(float dx, float dy, float dz) {
		return this.rotation().conjugate().transform(new Vector3f(dx, dy, dz));
	}

	Vector3f position() {
		return this.toModel(0.0F, 0.0F, this.distance).add(this.x, this.y, this.z);
	}
}
