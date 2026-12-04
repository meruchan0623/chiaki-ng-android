// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.metallic.chiaki.render

/**
 * OpenGL ES 3.00 shader sources for Chiaki video post-processing:
 * - External OES texture sampling from MediaCodec SurfaceTexture
 * - Debanding (directional multi-tap gradient smoothing)
 * - CAS / RCAS sharpening (AMD FidelityFX Contrast Adaptive / Robust CAS)
 * - ShadowBoost (ported directly from gui/src/shadowboost.cpp)
 * - Color adjustments (brightness, contrast, saturation, gamma, color temperature)
 * - Aspect-ratio & Zoom-to-Fill vertex transform
 */
object ShaderPrograms {

    const val VERTEX_SHADER_ES300 = """#version 300 es
precision highp float;

layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;

uniform mat4 uMvpMatrix;
uniform mat4 uTexMatrix;

out vec2 vTexCoord;

void main() {
    gl_Position = uMvpMatrix * vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
"""

    const val FRAGMENT_SHADER_ES300 = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
out vec4 fragColor;

uniform samplerExternalOES uTexture;
uniform vec2 uTexelSize;

// ShadowBoost: vec3(floor, 1.0 / span, 1.5 * percent / 100.0)
uniform vec3 uShadowCurve;

// Sharpening: 0 = OFF, 1 = CAS, 2 = RCAS
uniform int uSharpenMode;
uniform float uSharpenStrength;

// Debanding
uniform int uDebandEnabled;
uniform float uDebandThreshold;
uniform int uDebandIterations;

// Color adjustments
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

vec3 applyCas(vec2 uv, vec3 e, float strength) {
    vec3 b = texture(uTexture, uv + vec2(0.0, -uTexelSize.y)).rgb;
    vec3 d = texture(uTexture, uv + vec2(-uTexelSize.x, 0.0)).rgb;
    vec3 f = texture(uTexture, uv + vec2(uTexelSize.x, 0.0)).rgb;
    vec3 h = texture(uTexture, uv + vec2(0.0, uTexelSize.y)).rgb;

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

vec3 applyRcas(vec2 uv, vec3 e, float strength) {
    vec3 b = texture(uTexture, uv + vec2(0.0, -uTexelSize.y)).rgb;
    vec3 d = texture(uTexture, uv + vec2(-uTexelSize.x, 0.0)).rgb;
    vec3 f = texture(uTexture, uv + vec2(uTexelSize.x, 0.0)).rgb;
    vec3 h = texture(uTexture, uv + vec2(0.0, uTexelSize.y)).rgb;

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
        color = applyCas(vTexCoord, color, uSharpenStrength);
    } else if (uSharpenMode == 2 && uSharpenStrength > 0.001) {
        color = applyRcas(vTexCoord, color, uSharpenStrength);
    }

    color = applyShadowBoost(color);
    color = applyColorAdjust(color);

    fragColor = vec4(color, 1.0);
}
"""
}
