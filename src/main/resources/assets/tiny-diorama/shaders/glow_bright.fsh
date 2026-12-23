#version 330

#moj_import <tiny-diorama:scene.glsl>

uniform sampler2D LampSampler;
uniform sampler2D SceneSampler;

in vec2 texCoord;

out vec4 fragColor;

float peak(vec3 c) {
    return max(c.r, max(c.g, c.b));
}

// Keeps only what shines: the bright parts of lamps, and at night also everything that is brightly lit, such as windows.
void main() {
    vec2 size = vec2(dFdx(texCoord.x), dFdy(texCoord.y));
    vec3 sum = vec3(0.0);
    for (int x = 0; x < 4; x++) {
        for (int y = 0; y < 4; y++) {
            vec2 uv = texCoord + (vec2(x, y) - 1.5) * 0.25 * size;
            vec3 lamp = texture(LampSampler, uv).rgb;
            vec3 scene = texture(SceneSampler, uv).rgb;
            sum += lamp * smoothstep(0.55, 0.95, peak(lamp));
            sum += scene * smoothstep(0.7, 1.0, peak(scene)) * Glow.y;
        }
    }
    fragColor = vec4(sum / 16.0, 1.0);
}
