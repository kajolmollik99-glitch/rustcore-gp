package com.example.rusthello

import android.opengl.GLES30

/** GLSL ES 3.00 programs and compile/link helpers for the GL renderer. */
object Shaders {

    const val ATTR_POS = 0
    const val ATTR_NORMAL = 1
    const val ATTR_UV = 2
    const val ATTR_COLOR = 3

    const val SPR_ATTR_POS = 0
    const val SPR_ATTR_UV = 1
    const val SPR_ATTR_COLOR = 2
    const val SPR_ATTR_MODE = 3

    val MAIN_VERT = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in vec3 aColor;
uniform mat4 uModel;
uniform mat4 uViewProj;
uniform mat4 uLightVP;
out vec3 vWorldPos;
out vec3 vNormal;
out vec2 vUv;
out vec3 vColor;
out vec4 vShadowCoord;
void main() {
    vec4 world = uModel * vec4(aPos, 1.0);
    vWorldPos = world.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vUv = aUv;
    vColor = aColor;
    vShadowCoord = uLightVP * world;
    gl_Position = uViewProj * world;
}
"""

    val MAIN_FRAG = """#version 300 es
precision highp float;
precision highp sampler2D;

in vec3 vWorldPos;
in vec3 vNormal;
in vec2 vUv;
in vec3 vColor;
in vec4 vShadowCoord;

uniform sampler2D uAlbedoMap;
uniform sampler2D uNormalRoughMap;
uniform sampler2D uShadowMap;
uniform vec3 uCameraPos;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uSkyColor;
uniform vec3 uGroundColor;
uniform vec3 uTint;
uniform vec3 uEmissive;
uniform float uRoughness;
uniform float uMetallic;
uniform float uUseTextures;
uniform float uShadowTexel;
uniform float uShadowStrength;

out vec4 fragColor;

const float PI = 3.14159265359;

float DistributionGGX(float NdotH, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float d = NdotH * NdotH * (a2 - 1.0) + 1.0;
    return a2 / max(PI * d * d, 1e-6);
}

float GeometrySchlickGGX(float NdotX, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return NdotX / max(NdotX * (1.0 - k) + k, 1e-6);
}

float GeometrySmith(float NdotV, float NdotL, float roughness) {
    return GeometrySchlickGGX(NdotV, roughness) * GeometrySchlickGGX(NdotL, roughness);
}

vec3 FresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

float sampleShadow(vec4 coord, float bias) {
    vec3 p = coord.xyz / coord.w;
    vec2 uv = p.xy * 0.5 + 0.5;
    float z = p.z * 0.5 + 0.5;
    if (uv.x <= 0.001 || uv.x >= 0.999 || uv.y <= 0.001 || uv.y >= 0.999 || z >= 1.0) {
        return 1.0;
    }
    float sum = 0.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 off = vec2(float(x), float(y)) * uShadowTexel;
            float depth = texture(uShadowMap, uv + off).r;
            sum += (z - bias > depth) ? 0.0 : 1.0;
        }
    }
    float pcf = sum / 9.0;
    return mix(1.0, pcf, uShadowStrength);
}

void main() {
    vec3 geomN = normalize(vNormal);
    vec3 V = normalize(uCameraPos - vWorldPos);

    vec3 base = vColor * uTint;
    float roughness = clamp(uRoughness, 0.04, 1.0);
    vec3 N = geomN;

    if (uUseTextures > 0.5) {
        vec3 texAlb = texture(uAlbedoMap, vUv).rgb;
        // sRGB-ish texture data -> linear working space.
        base *= pow(max(texAlb, vec3(0.0)), vec3(2.2));
        vec4 nr = texture(uNormalRoughMap, vUv);
        vec3 nTex = nr.xyz * 2.0 - 1.0;
        // Derivative-based cotangent frame (no extra tangent vertex stream needed).
        vec3 dp1 = dFdx(vWorldPos);
        vec3 dp2 = dFdy(vWorldPos);
        vec2 du1 = dFdx(vUv);
        vec2 du2 = dFdy(vUv);
        vec3 dp2perp = cross(dp2, geomN);
        vec3 dp1perp = cross(geomN, dp1);
        vec3 T = normalize(dp2perp * du1.x + dp1perp * du2.x + vec3(1e-7, 1e-7, 0.0));
        vec3 B = normalize(dp2perp * du1.y + dp1perp * du2.y + vec3(0.0, 1e-7, 1e-7));
        N = normalize(T * nTex.x + B * nTex.y + geomN * nTex.z);
        roughness = clamp(nr.a * uRoughness, 0.04, 1.0);
    } else {
        base = pow(max(base, vec3(0.0)), vec3(2.2));
    }

    float NdotV = max(dot(N, V), 0.001);
    vec3 L = normalize(uSunDir);
    float NdotL = max(dot(N, L), 0.0);
    vec3 H = normalize(V + L);
    float NdotH = max(dot(N, H), 0.0);
    float VdotH = max(dot(V, H), 0.0);

    vec3 F0 = mix(vec3(0.04), base, uMetallic);
    float D = DistributionGGX(NdotH, roughness);
    float G = GeometrySmith(NdotV, NdotL, roughness);
    vec3 F = FresnelSchlick(VdotH, F0);
    vec3 spec = (D * G * F) / max(4.0 * NdotV * NdotL, 1e-4);
    vec3 kD = (vec3(1.0) - F) * (1.0 - uMetallic);
    vec3 diffuse = kD * base / PI;

    float bias = max(0.00028 * (1.0 - max(dot(geomN, L), 0.0)), 0.000055);
    float shadow = sampleShadow(vShadowCoord, bias);
    vec3 direct = (diffuse + spec) * uSunColor * NdotL * shadow;

    // Hemisphere sky/ground irradiance.
    float hemi = N.y * 0.5 + 0.5;
    vec3 hemispheric = mix(uGroundColor, uSkyColor, hemi);
    vec3 ambient = base * (1.0 - uMetallic) * hemispheric * 0.85;

    // Subtle procedural environment reflection: horizon band + sun glint.
    vec3 R = reflect(-V, N);
    float horizon = exp(-abs(R.y - 0.07) * 11.0);
    vec3 env = mix(uGroundColor * 0.7, uSkyColor * 1.15, smoothstep(-0.2, 0.55, R.y));
    env += vec3(1.0, 0.95, 0.86) * horizon * (0.55 + 0.9 * pow(max(dot(R, L), 0.0), 12.0));
    float grazing = pow(1.0 - NdotV, 5.0);
    vec3 envF = F0 + (max(vec3(1.0 - roughness), F0) - F0) * grazing;
    float envWeight = (0.16 + 0.34 * uMetallic) * (1.0 - roughness * 0.62);
    vec3 envLight = env * envF * envWeight;

    // Glossy clear-coat style rim on painted bodywork, helmet visor and halo.
    float rim = pow(1.0 - NdotV, 3.5);
    vec3 coat = vec3(1.0, 0.98, 0.94) * rim * (1.0 - roughness) * 0.22 * shadow;

    vec3 color = direct + ambient + envLight + coat + uEmissive;
    // Filmic-ish tone map and display gamma.
    color = color / (color + vec3(1.0));
    color = pow(max(color, vec3(0.0)), vec3(1.0 / 2.2));
    fragColor = vec4(color, 1.0);
}
"""

    val SHADOW_VERT = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
uniform mat4 uModel;
uniform mat4 uLightVP;
void main() {
    gl_Position = uLightVP * uModel * vec4(aPos, 1.0);
}
"""

    val SHADOW_FRAG = """#version 300 es
precision mediump float;
out vec4 fragColor;
void main() {
    fragColor = vec4(1.0);
}
"""

    val SPRITE_VERT = """#version 300 es
precision highp float;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec4 aColor;
layout(location = 3) in float aMode;
uniform mat4 uViewProj;
out vec2 vUv;
out vec4 vColor;
out float vMode;
void main() {
    vUv = aUv;
    vColor = aColor;
    vMode = aMode;
    gl_Position = uViewProj * vec4(aPos, 1.0);
}
"""

    val SPRITE_FRAG = """#version 300 es
precision highp float;
in vec2 vUv;
in vec4 vColor;
in float vMode;
uniform float uTime;
out vec4 fragColor;
void main() {
    vec2 p = vUv * 2.0 - 1.0;
    float r = length(p);
    float a;
    if (vMode < 0.5) {
        // Soft additive glow / exhaust bloom.
        a = pow(max(1.0 - r, 0.0), 2.4);
    } else if (vMode < 1.5) {
        // Screen-space heat shimmer ribbon: animated ripples fading at edges.
        float ripple = 0.5 + 0.5 * sin(vUv.y * 22.0 + uTime * 13.0 + sin(vUv.x * 11.0 + uTime * 4.0) * 1.2);
        float edge = (1.0 - smoothstep(0.15, 1.0, abs(p.x))) * (1.0 - smoothstep(0.0, 1.0, abs(p.y)));
        a = edge * (0.18 + 0.38 * ripple) * pow(max(1.0 - r * 0.55, 0.0), 1.6);
    } else {
        // Titanium skid-block spark.
        a = pow(max(1.0 - r, 0.0), 1.5) * (0.55 + 0.45 * sin((p.x + p.y) * 5.0 + uTime * 40.0));
    }
    float energy = a * vColor.a;
    fragColor = vec4(vColor.rgb * energy, 1.0);
}
"""

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) throw RuntimeException("glCreateShader failed")
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("GLSL compile failed: $log")
        }
        return shader
    }

    fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            throw RuntimeException("glCreateProgram failed")
        }
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw RuntimeException("GLSL link failed: $log")
        }
        return program
    }
}
