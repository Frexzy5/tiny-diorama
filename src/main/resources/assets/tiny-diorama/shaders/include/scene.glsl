#ifndef TINY_DIORAMA_SCENE_GLSL
#define TINY_DIORAMA_SCENE_GLSL

layout(std140) uniform SceneInfo {
    mat4 ViewProj;
    mat4 InvViewProj;
    mat4 ShadowViewProj;
    vec4 CameraPos;   // w: 1 if clip space depth goes from 0 to 1
    vec4 CameraDir;   // w: height of the table
    vec4 SunDir;      // w: strength of the shadows
    vec4 TableColor;
    vec4 BackColor;
    vec4 ShadowColor;
    vec4 Center;      // w: radius of the model
    vec4 Focus;       // distance, sharp range, distance until fully blurred, largest blur in pixels
    vec4 Look;        // blur samples, saturation, width of the shadow map in blocks, vignette
    vec4 PixelSize;   // size of one output pixel
    vec4 Globe;       // height of its center, radius, position in the snow loop, 1 if there is one
    vec4 Glow;        // strength, share of brightly lit things, width in pixels of the glow texture, brightness of the studio
};

float clipDepth(float depth) {
    return CameraPos.w > 0.5 ? depth : depth * 2.0 - 1.0;
}

float textureDepth(float clip) {
    return CameraPos.w > 0.5 ? clip : clip * 0.5 + 0.5;
}

vec3 worldPosition(vec2 uv, float depth) {
    vec4 p = InvViewProj * vec4(uv * 2.0 - 1.0, clipDepth(depth), 1.0);
    return p.xyz / p.w;
}

#endif
