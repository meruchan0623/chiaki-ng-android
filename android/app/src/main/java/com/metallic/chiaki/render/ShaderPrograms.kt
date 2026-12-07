// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

/**
 * OpenGL ES 3.00 shader sources for Chiaki video post-processing:
 * - External OES texture sampling from MediaCodec SurfaceTexture
 * - Vertex-precomputed cardinal neighbor UVs (eliminates fragment dependent ALU texture offsets)
 * - Debanding (directional multi-tap gradient smoothing)
 * - CAS / RCAS / FSR 1.0 (EASU + RCAS) spatial sharpening ported from gui/res/shaders/FSR.glsl
 * - ShadowBoost (ported directly from gui/src/shadowboost.cpp)
 * - Fast-path bypassed color adjustments
 * - Aspect-ratio & Zoom-to-Fill vertex transform
 */
object ShaderPrograms {

    const val VERTEX_SHADER_ES300 = """#version 300 es
precision highp float;

layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;

uniform mat4 uMvpMatrix;
uniform mat4 uTexMatrix;
uniform vec2 uTexelSize;

out vec2 vTexCoord;
out vec4 vNeighborCardinal0; // xy = top (0, -dy), zw = left (-dx, 0)
out vec4 vNeighborCardinal1; // xy = right (dx, 0), zw = bottom (0, dy)

void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 0.0, 1.0);
    vec2 uv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    vTexCoord = uv;
    vNeighborCardinal0 = vec4(uv + vec2(0.0, -uTexelSize.y), uv + vec2(-uTexelSize.x, 0.0));
    vNeighborCardinal1 = vec4(uv + vec2(uTexelSize.x, 0.0), uv + vec2(0.0, uTexelSize.y));
}
"""

    const val FRAGMENT_SHADER_ES300 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
in vec4 vNeighborCardinal0;
in vec4 vNeighborCardinal1;
out vec4 fragColor;

uniform samplerExternalOES uTexture;
uniform vec2 uTexelSize;

// ShadowBoost: vec3(floor, 1.0 / span, 1.5 * percent / 100.0)
uniform vec3 uShadowCurve;

// Sharpening: 0 = OFF, 1 = CAS, 2 = RCAS, 3 = FSR (EASU + RCAS)
uniform int uSharpenMode;
uniform float uSharpenStrength;

// Debanding
uniform int uDebandEnabled;
uniform float uDebandThreshold;
uniform int uDebandIterations;

// Color adjustments
uniform int uColorAdjustActive;
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uGamma;
uniform float uColorTemp;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 sampleDeband(vec2 uv, vec3 center) {
    vec3 acc = center;
    float threshold = max(uDebandThreshold * 0.06, 0.002);
    int iters = clamp(uDebandIterations, 1, 4);
    for (int i = 1; i <= 4; ++i) {
        if (i > iters) break;
        float radius = float(i) * 4.0;
        float angle = hash12(uv * 1024.0 + float(i) * 17.3) * 6.2831853;
        vec2 dir = vec2(cos(angle), sin(angle)) * uTexelSize * radius;

        vec3 s1 = texture(uTexture, uv + dir).rgb;
        vec3 s2 = texture(uTexture, uv - dir).rgb;
        vec3 s3 = texture(uTexture, uv + vec2(-dir.y, dir.x)).rgb;
        vec3 s4 = texture(uTexture, uv - vec2(-dir.y, dir.x)).rgb;

        vec3 avg = (s1 + s2 + s3 + s4) * 0.25;
        vec3 diff = abs(acc - avg);
        float maxDiff = max(max(diff.r, diff.g), diff.b);
        float blend = smoothstep(threshold, threshold * 0.25, maxDiff);
        acc = mix(acc, avg, blend * 0.5);
    }
    // Subtle triangular dither to prevent 8-bit quantization banding
    float dither = (hash12(gl_FragCoord.xy) + hash12(gl_FragCoord.xy + 13.7) - 1.0) / 255.0;
    return clamp(acc + dither * 0.5, 0.0, 1.0);
}

vec3 applyCas(vec3 e, float strength) {
    vec3 b = texture(uTexture, vNeighborCardinal0.xy).rgb;
    vec3 d = texture(uTexture, vNeighborCardinal0.zw).rgb;
    vec3 f = texture(uTexture, vNeighborCardinal1.xy).rgb;
    vec3 h = texture(uTexture, vNeighborCardinal1.zw).rgb;

    vec3 mnRGB = min(min(min(d, e), min(f, b)), h);
    vec3 mxRGB = max(max(max(d, e), max(f, b)), h);

    vec3 rcpMRGB = 1.0 / max(mxRGB, vec3(1e-5));
    vec3 ampRGB = clamp(min(mnRGB, 2.0 - mxRGB) * rcpMRGB, 0.0, 1.0);
    ampRGB = sqrt(ampRGB);

    float peak = -1.0 / mix(8.0, 5.0, clamp(strength, 0.0, 1.0));
    vec3 wRGB = ampRGB * peak;
    vec3 rcpWeightRGB = 1.0 / (1.0 + 4.0 * wRGB);

    vec3 outColor = ((b + d + f + h) * wRGB + e) * rcpWeightRGB;
    return clamp(outColor, 0.0, 1.0);
}

vec3 applyRcasFromTaps(vec3 e, vec3 b, vec3 d, vec3 f, vec3 h, float strength) {
    float bL = dot(b, vec3(0.299, 0.587, 0.114));
    float dL = dot(d, vec3(0.299, 0.587, 0.114));
    float eL = dot(e, vec3(0.299, 0.587, 0.114));
    float fL = dot(f, vec3(0.299, 0.587, 0.114));
    float hL = dot(h, vec3(0.299, 0.587, 0.114));

    // Noise detection
    float nz = 0.25 * (bL + dL + fL + hL) - eL;
    float maxL = max(max(max(bL, dL), max(fL, hL)), eL);
    float minL = min(min(min(bL, dL), min(fL, hL)), eL);
    nz = clamp(abs(nz) / max(maxL - minL, 1e-4), 0.0, 1.0);
    nz = -0.5 * nz + 1.0;

    vec3 mn4 = min(min(b, d), min(f, h));
    vec3 mx4 = max(max(b, d), max(f, h));

    vec3 hitMin = mn4 / max(4.0 * mx4, vec3(1e-5));
    vec3 hitMax = (1.0 - mx4) / max(4.0 * mn4 - 4.0, vec3(-1e-5));
    vec3 lobeRGB = max(-hitMin, hitMax);
    float lobe = max(-0.1875, min(max(lobeRGB.r, max(lobeRGB.g, lobeRGB.b)), 0.0)) * clamp(strength, 0.0, 1.0) * nz;

    vec3 outColor = (lobe * (b + d + f + h) + e) / (4.0 * lobe + 1.0);
    return clamp(outColor, 0.0, 1.0);
}

vec3 applyRcas(vec3 e, float strength) {
    vec3 b = texture(uTexture, vNeighborCardinal0.xy).rgb;
    vec3 d = texture(uTexture, vNeighborCardinal0.zw).rgb;
    vec3 f = texture(uTexture, vNeighborCardinal1.xy).rgb;
    vec3 h = texture(uTexture, vNeighborCardinal1.zw).rgb;
    return applyRcasFromTaps(e, b, d, f, h, strength);
}

// Mobile single-pass AMD FidelityFX Super Resolution 1.0 (EASU directional Lanczos2 + RCAS)
void fsrEasuTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len, float lob, float clp, vec3 c) {
    vec2 v = vec2(off.x * dir.x + off.y * dir.y, off.x * (-dir.y) + off.y * dir.x);
    v *= len;
    float d2 = min(v.x * v.x + v.y * v.y, clp);
    float wB = 0.4 * d2 - 1.0;
    float wA = lob * d2 - 1.0;
    wB *= wB;
    wA *= wA;
    wB = 1.5625 * wB - 0.5625;
    float w = wB * wA;
    aC += c * w;
    aW += w;
}

vec3 applyFsr(vec2 uv, vec3 center, float strength) {
    vec3 b = texture(uTexture, vNeighborCardinal0.xy).rgb;
    vec3 d = texture(uTexture, vNeighborCardinal0.zw).rgb;
    vec3 f = texture(uTexture, vNeighborCardinal1.xy).rgb;
    vec3 h = texture(uTexture, vNeighborCardinal1.zw).rgb;

    vec3 a = texture(uTexture, uv + vec2(-uTexelSize.x, -uTexelSize.y)).rgb;
    vec3 c = texture(uTexture, uv + vec2( uTexelSize.x, -uTexelSize.y)).rgb;
    vec3 g = texture(uTexture, uv + vec2(-uTexelSize.x,  uTexelSize.y)).rgb;
    vec3 i = texture(uTexture, uv + vec2( uTexelSize.x,  uTexelSize.y)).rgb;

    const vec3 lumaW = vec3(0.299, 0.587, 0.114);
    float bL = dot(b, lumaW);
    float dL = dot(d, lumaW);
    float eL = dot(center, lumaW);
    float fL = dot(f, lumaW);
    float hL = dot(h, lumaW);

    float dirX = fL - dL;
    float dirY = hL - bL;
    float lenX = clamp(abs(dirX) / max(max(abs(fL - eL), abs(eL - dL)), 1e-4), 0.0, 1.0);
    float lenY = clamp(abs(dirY) / max(max(abs(hL - eL), abs(eL - bL)), 1e-4), 0.0, 1.0);
    float len2 = lenX * lenX + lenY * lenY;

    vec2 dir = vec2(dirX, dirY);
    float dirR = dir.x * dir.x + dir.y * dir.y;
    if (dirR < 1e-5) {
        dir = vec2(1.0, 0.0);
    } else {
        dir *= inversesqrt(dirR);
    }

    float stretch = (1.0 / (max(abs(dir.x), abs(dir.y)) + 1e-5));
    float aniso = clamp(len2 * 0.5, 0.0, 1.0);
    vec2 len = vec2(1.0 + (stretch - 1.0) * aniso, 1.0 - 0.5 * aniso);
    float lob = 0.5 + (0.21 - 0.5) * aniso;
    float clp = 1.0 / lob;

    vec2 pp = fract(uv / max(uTexelSize, vec2(1e-6))) - 0.5;
    vec3 aC = vec3(0.0);
    float aW = 0.0;
    fsrEasuTap(aC, aW, vec2(-1.0, -1.0) - pp, dir, len, lob, clp, a);
    fsrEasuTap(aC, aW, vec2( 0.0, -1.0) - pp, dir, len, lob, clp, b);
    fsrEasuTap(aC, aW, vec2( 1.0, -1.0) - pp, dir, len, lob, clp, c);
    fsrEasuTap(aC, aW, vec2(-1.0,  0.0) - pp, dir, len, lob, clp, d);
    fsrEasuTap(aC, aW, vec2( 0.0,  0.0) - pp, dir, len, lob, clp, center);
    fsrEasuTap(aC, aW, vec2( 1.0,  0.0) - pp, dir, len, lob, clp, f);
    fsrEasuTap(aC, aW, vec2(-1.0,  1.0) - pp, dir, len, lob, clp, g);
    fsrEasuTap(aC, aW, vec2( 0.0,  1.0) - pp, dir, len, lob, clp, h);
    fsrEasuTap(aC, aW, vec2( 1.0,  1.0) - pp, dir, len, lob, clp, i);

    vec3 easu = aC / max(aW, 1e-5);
    vec3 min4 = min(min(b, d), min(f, h));
    vec3 max4 = max(max(b, d), max(f, h));
    easu = clamp(easu, min(min4, center), max(max4, center));

    // Follow EASU reconstruction with RCAS crispness pass
    return applyRcasFromTaps(easu, b, d, f, h, strength);
}

vec3 applyShadowBoost(vec3 color) {
    if (uShadowCurve.z <= 0.0) return color;
    // Ported verbatim from gui/src/shadowboost.cpp
    vec3 shadow = max(color - uShadowCurve.x, vec3(0.0));
    float peak = max(max(shadow.r, shadow.g), shadow.b);
    float weight = 1.0 - min(peak * uShadowCurve.y, 1.0);
    color += shadow * (uShadowCurve.z * weight * weight);
    return clamp(color, 0.0, 1.0);
}

vec3 applyColorAdjust(vec3 color) {
    // Brightness & Contrast
    color = (color - 0.5) * uContrast + 0.5 + uBrightness;
    color = clamp(color, 0.0, 1.0);

    // Color temperature (warmth/coolness shift)
    if (abs(uColorTemp) > 0.001) {
        vec3 tempShift = vec3(
            1.0 + uColorTemp * 0.12,
            1.0 + uColorTemp * 0.02,
            1.0 - uColorTemp * 0.12
        );
        color = clamp(color * tempShift, 0.0, 1.0);
    }

    // Saturation
    float luma = dot(color, vec3(0.2126, 0.7152, 0.0722));
    color = mix(vec3(luma), color, uSaturation);
    color = clamp(color, 0.0, 1.0);

    // Gamma
    if (abs(uGamma - 1.0) > 0.001) {
        color = pow(max(color, vec3(0.0)), vec3(1.0 / max(uGamma, 0.1)));
    }
    return clamp(color, 0.0, 1.0);
}

void main() {
    vec3 color = texture(uTexture, vTexCoord).rgb;

    if (uDebandEnabled != 0) {
        color = sampleDeband(vTexCoord, color);
    }

    if (uSharpenMode == 1 && uSharpenStrength > 0.001) {
        color = applyCas(color, uSharpenStrength);
    } else if (uSharpenMode == 2 && uSharpenStrength > 0.001) {
        color = applyRcas(color, uSharpenStrength);
    } else if (uSharpenMode == 3 && uSharpenStrength > 0.001) {
        color = applyFsr(vTexCoord, color, uSharpenStrength);
    }

    color = applyShadowBoost(color);
    if (uColorAdjustActive != 0) {
        color = applyColorAdjust(color);
    }

    fragColor = vec4(color, 1.0);
}
"""
}
