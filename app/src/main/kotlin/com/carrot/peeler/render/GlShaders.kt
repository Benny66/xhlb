package com.carrot.peeler.render

import android.opengl.GLES30

/**
 * 着色器源码与 program 编译（GLES 3.0）。
 *
 * 全部光照参数走 uniform（值在 [RenderTuning]），着色器里**不出现第二份魔数**——
 * 两套常量是「调完参看不出变化」的经典来源。
 *
 * 胡萝卜的片元着色器逐条对应 design D6：
 * 主光 + 半球环境光 + 双层镜面 + 边缘光 + 纵向明暗 + 伪高度 bump + 表皮细节增益，
 * `aMaterial == 1` 的顶点换蒂盘色并把镜面增益 ×0.35。
 */
object GlShaders {

    /**
     * 编译 + 链接一个 program；失败直接抛异常（真机上表现为一条 `shader compile failed` 日志，
     * 而不是一个黑屏 + 无信息的空指针）。
     */
    fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragment = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertex)
        GLES30.glAttachShader(program, fragment)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            error("shader compile failed (link): $log")
        }
        GLES30.glDeleteShader(vertex)
        GLES30.glDeleteShader(fragment)
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("shader compile failed (${if (type == GLES30.GL_VERTEX_SHADER) "vertex" else "fragment"}): $log")
        }
        return shader
    }

    /** 胡萝卜的顶点着色器：40B 交错顶点（pos / normal / uv / part / wind）。 */
    val CARROT_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aPart;
layout(location = 4) in float aWind;

uniform mat4 uModelViewProjection;
uniform mat4 uModel;
uniform mat3 uNormalMatrix;

out vec3 vWorldPosition;
out vec3 vNormal;
out vec2 vUv;
out float vPart;
out float vWind;

void main() {
    vec4 world = uModel * vec4(aPosition, 1.0);
    vWorldPosition = world.xyz;
    vNormal = uNormalMatrix * aNormal;
    vUv = aUv;
    vPart = aPart;
    vWind = aWind;
    gl_Position = uModelViewProjection * vec4(aPosition, 1.0);
}
"""

    /**
     * 胡萝卜的片元着色器（integrate-blender-carrot design D4：三材质分区）。
     *
     * - `vPart < 0.25` 表皮：skin albedo × normal 贴图（UV 导数 TBN）× roughness 高光抑制，
     *   削开区按 `PeelMask` 混 `carrot_flesh.png`（`smoothstep(PEEL_EDGE_LO, PEEL_EDGE_HI, mask)`），
     *   保留 `PEEL_DENT_*` 凹陷与削口环带公式；
     * - `0.25 ≤ vPart < 0.75` 冠基：常量 `#6E7B3A`、粗糙度 0.86、不采样法线 / 掩码；
     * - `vPart ≥ 0.75` 缨叶：`carrot_leaf.png`（RGBA），`alpha < uLeafAlphaCutoff` discard，
     *   双面（`gl_FrontFacing` 翻法线），不采样掩码、不受削皮影响。
     *
     * 光照公式沿用原实现（主光 + 半球环境光 + 双层镜面 + 边缘光 + 纵向明暗），
     * 只把伪高度 bump 换成法线贴图、把高光按粗糙度调制。
     */
    val CARROT_FRAGMENT = """#version 300 es
precision highp float;

in vec3 vWorldPosition;
in vec3 vNormal;
in vec2 vUv;
in float vPart;
in float vWind;

uniform sampler2D uSkin;
uniform sampler2D uFlesh;
uniform sampler2D uNormalMap;
uniform sampler2D uRoughness;
uniform sampler2D uLeaf;
uniform sampler2D uPeelMask;

// 本根的贴图采样偏移（按 seed 变，CPU 侧 CarrotRenderer3D.uvOffset）；只作用于表皮 / 果肉 / 法线 / 粗糙度，
// 不作用于掩码与缨叶图集。
uniform vec2 uTextureUvOffset;
uniform float uLeafAlphaCutoff;

uniform vec3 uCameraPosition;
uniform vec3 uKeyDirection;
uniform vec3 uKeyColor;
uniform vec3 uHemiGround;
uniform vec3 uHemiSky;
uniform vec3 uRimColor;
uniform vec3 uStemAlbedo;

uniform float uDiffuseGain;
uniform float uSkinSpecNarrowPow;
uniform float uSkinSpecNarrowGain;
uniform float uSkinSpecWidePow;
uniform float uSkinSpecWideGain;
uniform float uFleshSpecNarrowPow;
uniform float uFleshSpecNarrowGain;
uniform float uFleshSpecWidePow;
uniform float uFleshSpecWideGain;
uniform vec3 uFleshLitScale;
uniform float uStemSpecScale;
uniform float uRimGain;
uniform float uRimPower;
uniform float uVerticalShadeLow;
uniform float uVerticalShadeEdgeLo;
uniform float uVerticalShadeEdgeHi;
uniform float uHalfExtentY;

uniform vec2 uMaskTexelSize;
uniform float uPeelEdgeLo;
uniform float uPeelEdgeHi;
uniform float uPeelRingLo;
uniform float uPeelRingHi;
uniform float uPeelEdgeDarkGain;
uniform float uPeelEdgeLightGain;
uniform float uPeelDentNeighborTexels;
uniform float uPeelRingNeighborTexels;
uniform float uPeelDentStrength;
uniform float uPeelDentSlopeRef;
uniform float uPeelDentVScale;

out vec4 outColor;

void main() {
    // 切线与副切线由屏幕空间导数反解：必须在**一致控制流**里算（ES 3.0 对非一致分支里的导数未定义）。
    vec3 dpdx = dFdx(vWorldPosition);
    vec3 dpdy = dFdy(vWorldPosition);
    vec2 duvdx = dFdx(vUv);
    vec2 duvdy = dFdy(vUv);
    float det = duvdx.x * duvdy.y - duvdy.x * duvdx.y;
    vec3 T = vec3(1.0, 0.0, 0.0);
    vec3 B = vec3(0.0, 1.0, 0.0);
    if (abs(det) > 1e-12) {
        T = normalize((dpdx * duvdy.y - dpdy * duvdx.y) * sign(det));
        B = normalize((-dpdx * duvdy.x + dpdy * duvdx.x) * sign(det));
    }

    vec3 N = normalize(vNormal);
    vec3 V = normalize(uCameraPosition - vWorldPosition);
    vec3 L = normalize(uKeyDirection);
    vec3 H = normalize(L + V);

    // ---------------------------------------------------------------- 缨叶（part = 1.0）
    if (vPart >= 0.75) {
        vec4 leaf = texture(uLeaf, vUv);
        if (leaf.a < uLeafAlphaCutoff) discard;
        if (!gl_FrontFacing) N = -N;
        vec3 leafAlbedo = leaf.rgb * leaf.rgb;
        float leafHemi = 0.5 + 0.5 * N.y;
        vec3 leafAmbient = mix(uHemiGround, uHemiSky, leafHemi);
        float leafNdl = max(dot(N, L), 0.0);
        // 叶片略有透光（+0.10 常数项），背面不至于死黑
        vec3 leafColor = leafAlbedo * (leafAmbient + uKeyColor * (leafNdl * uDiffuseGain + 0.10));
        leafColor += uRimColor * pow(1.0 - max(dot(N, V), 0.0), uRimPower) * uRimGain;
        leafColor *= mix(
            uVerticalShadeLow,
            1.0,
            smoothstep(uVerticalShadeEdgeLo, uVerticalShadeEdgeHi, vWorldPosition.y / uHalfExtentY)
        );
        outColor = vec4(sqrt(max(leafColor, 0.0)), 1.0);
        return;
    }

    // ---------------------------------------------------------------- 表皮 / 冠基（part < 0.75）
    float isStem = step(0.25, vPart) * step(vPart, 0.75);

    vec2 texUv = vUv + uTextureUvOffset;

    // ---- 削开处：掩码是唯一真值，与贴图同一套 uv（不吃采样偏移）----
    vec2 neighbour = uMaskTexelSize * uPeelDentNeighborTexels;
    float mCenter = texture(uPeelMask, vUv).r;
    float mUp = texture(uPeelMask, vUv + vec2(neighbour.x, 0.0)).r;
    float mUm = texture(uPeelMask, vUv - vec2(neighbour.x, 0.0)).r;
    float mTp = texture(uPeelMask, vUv + vec2(0.0, neighbour.y)).r;
    float mTm = texture(uPeelMask, vUv - vec2(0.0, neighbour.y)).r;
    vec2 ringNeighbour = uMaskTexelSize * uPeelRingNeighborTexels;
    float maskRing = 0.4 * mCenter + 0.15 * (
        texture(uPeelMask, vUv + vec2(ringNeighbour.x, 0.0)).r +
        texture(uPeelMask, vUv - vec2(ringNeighbour.x, 0.0)).r +
        texture(uPeelMask, vUv + vec2(0.0, ringNeighbour.y)).r +
        texture(uPeelMask, vUv - vec2(0.0, ringNeighbour.y)).r
    );

    float f = smoothstep(uPeelEdgeLo, uPeelEdgeHi, mCenter);
    f *= 1.0 - isStem;

    // 顶端 / 末端圆头是「切口」：断面是浅色果肉（vUv.y 落在 CAP_UV_SPAN 带内）
    float capZone = 1.0 - smoothstep(0.030, 0.052, min(vUv.y, 1.0 - vUv.y));
    f = max(f, capZone * (1.0 - isStem));

    vec3 skinAlbedo = texture(uSkin, texUv).rgb;
    vec3 fleshAlbedo = texture(uFlesh, texUv).rgb;
    vec3 albedo = mix(skinAlbedo, fleshAlbedo, f);
    albedo *= albedo;   // sRGB → 线性（gamma 2.0 近似，与末尾 sqrt() 配对）

    vec3 stemAlbedo = uStemAlbedo * uStemAlbedo;
    albedo = mix(albedo, stemAlbedo, isStem);
    float specScale = mix(1.0, uStemSpecScale, isStem);

    // ---- 法线贴图（只作用于未削开的表皮；冠基粗糙度 0.86、不采样法线）----
    float rough = mix(texture(uRoughness, texUv).r, 0.86, isStem);
    float gloss = clamp(1.0 - rough, 0.0, 1.0);
    float normalWeight = (1.0 - isStem) * (1.0 - f);
    if (normalWeight > 0.0) {
        vec3 nTex = texture(uNormalMap, texUv).xyz * 2.0 - 1.0;
        vec3 nrm = normalize(T * nTex.x + B * nTex.y + N * nTex.z);
        N = normalize(mix(N, nrm, normalWeight));
    }

    // ---- 凹陷（PEEL_DENT_*）：掩码邻居采样求斜率 + 解析切空间 ----
    vec2 grad = vec2(mUp - mUm, (mTp - mTm) * uPeelDentVScale) / (2.0 * uPeelDentNeighborTexels);
    float steep = smoothstep(0.0, uPeelDentSlopeRef, length(grad));
    if (steep > 0.0) {
        vec3 up = abs(N.y) > 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
        vec3 tangent = normalize(cross(up, N));
        vec3 bitangent = normalize(cross(N, tangent));
        vec2 dir = normalize(grad);
        N = normalize(N - (tangent * dir.x + bitangent * dir.y) * (uPeelDentStrength * steep));
    }

    // ---- 光照 ----
    float ndl = max(dot(N, L), 0.0);
    float ndh = max(dot(N, H), 0.0);

    // 双层高光：窄的是「翻过去的一道亮」，宽的是蜡感底光；材质按 f 在表皮 / 果肉之间插值，
    // 再按粗糙度调制（糙面压高光、光滑面更锐）
    float specNarrowPow = mix(uSkinSpecNarrowPow, uFleshSpecNarrowPow, f);
    float specNarrowGain = mix(uSkinSpecNarrowGain, uFleshSpecNarrowGain, f);
    float specWidePow = mix(uSkinSpecWidePow, uFleshSpecWidePow, f);
    float specWideGain = mix(uSkinSpecWideGain, uFleshSpecWideGain, f);
    float glossScale = mix(0.35, 1.0, gloss);
    float spec = (
        pow(ndh, specNarrowPow * (0.5 + gloss)) * specNarrowGain +
        pow(ndh, specWidePow) * specWideGain
    ) * glossScale * step(0.0, dot(N, L)) * specScale;

    float hemi = 0.5 + 0.5 * N.y;
    vec3 ambient = mix(uHemiGround, uHemiSky, hemi);
    vec3 lit = (ambient + uKeyColor * ndl * uDiffuseGain) * mix(vec3(1.0), uFleshLitScale, f);
    vec3 color = albedo * lit;
    color += uKeyColor * spec;

    // 削口环带：背光侧暗边 / 受光侧亮边两道不对称的边
    float fRing = smoothstep(uPeelRingLo, uPeelRingHi, maskRing) * (1.0 - isStem);
    float ring = fRing * (1.0 - fRing);
    color += uKeyColor * ring * (
        uPeelEdgeLightGain * pow(ndl, 1.5) - uPeelEdgeDarkGain * pow(1.0 - ndl, 1.5)
    );

    // 边缘光：只提轮廓，不参与塑形
    float rim = pow(1.0 - max(dot(N, V), 0.0), uRimPower);
    color += uRimColor * rim * uRimGain;

    // 纵向明暗：顶部受光、末端自遮挡。分母引用 CarrotGeometry.halfExtentY（含缨包围盒 maxY），不写死
    color *= mix(
        uVerticalShadeLow,
        1.0,
        smoothstep(uVerticalShadeEdgeLo, uVerticalShadeEdgeHi, vWorldPosition.y / uHalfExtentY)
    );

    outColor = vec4(sqrt(max(color, 0.0)), 1.0);
}
"""

    /**
     * 皮屑薄片的顶点着色器。
     *
     * 顶点已经是**世界坐标**（CPU 每帧按姿态重算后上传，D8），所以这里只有一次 VP 变换；
     * 没有 model 矩阵，也就没有「皮屑与胡萝卜两套变换对不上」这类问题。
     */
    val SHEET_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aBrightness;

uniform mat4 uViewProjection;

out vec3 vWorldPosition;
out vec3 vNormal;
out vec2 vUv;
out float vBrightness;

void main() {
    vWorldPosition = aPosition;
    vNormal = aNormal;
    vUv = aUv;
    // 落地片的层序亮度 + 接触阴影（飞行片恒 1.0）。放在顶点里而不是 uniform：
    // 同一次 `glDrawElements` 要画 120 片层序不同的落地片，「越早落地越暗」只能逐顶点带。
    vBrightness = aBrightness;
    gl_Position = uViewProjection * vec4(aPosition, 1.0);
}
"""

    /**
     * 皮屑薄片的片元着色器：单一主光 + 半球环境光 + 一点蜡感高光。
     *
     * **双面可见靠翻转法线**：薄片没有厚度，翻过来时必须把法线翻到朝相机那一侧，
     * 否则背面就是一片死黑（读作「黑色小碎片」）。用 `dot(N,V) < 0` 判据而不是 `gl_FrontFacing`——
     * 后者依赖三角形绕向，而绕向在两端圆头处是左右交替的，判错会闪。
     */
    val SHEET_FRAGMENT = """#version 300 es
precision highp float;

in vec3 vWorldPosition;
in vec3 vNormal;
in vec2 vUv;
in float vBrightness;

uniform sampler2D uSkin;
uniform sampler2D uFlesh;
uniform vec3 uCameraPosition;
uniform vec3 uKeyDirection;
uniform vec3 uKeyColor;
uniform vec3 uHemiGround;
uniform vec3 uHemiSky;
uniform float uDiffuseGain;
uniform float uSpecPow;
uniform float uSpecGain;

out vec4 outColor;

void main() {
    vec3 V = normalize(uCameraPosition - vWorldPosition);
    vec3 N = normalize(vNormal);
    // 双面：翻过来时把法线翻到朝相机那一侧，否则背面是死黑（读作「黑色小碎片」）。
    if (dot(N, V) < 0.0) N = -N;

    vec3 L = normalize(uKeyDirection);
    vec3 H = normalize(L + V);
    float ndl = max(dot(N, L), 0.0);
    float ndh = max(dot(N, H), 0.0);

    // 两面都用**表皮**贴图（小块随机区域）：实测换成「背面=果肉」之后，翻过来的皮是一块
    // 浅色刨花（同帧明暗比中位从 3.38 掉到 1.92、整堆读作木刨花），橘红才是让它读作胡萝卜皮的东西。
    vec3 albedo = texture(uSkin, vUv).rgb;
    albedo *= albedo;   // sRGB → 线性近似（与胡萝卜同一套）

    float hemi = 0.5 + 0.5 * N.y;
    vec3 ambient = mix(uHemiGround, uHemiSky, hemi);
    vec3 color = albedo * (ambient + uKeyColor * ndl * uDiffuseGain);
    color += uKeyColor * pow(ndh, uSpecPow) * uSpecGain;
    // 层序亮度 + 接触阴影（design D7）：皮堆要能「数出层」，靠的就是这个乘性系数 ——
    // 越早落地越暗（0.88→1.00），弧的两端（被上一片压住的那圈）再压到 0.90。
    color *= vBrightness;

    outColor = vec4(sqrt(max(color, 0.0)), 1.0);
}
"""

    /** 背景：全屏三角形。 */
    val BACKGROUND_VERTEX = """#version 300 es
layout(location = 0) in vec2 aPosition;
out vec2 vUv;
void main() {
    vUv = aPosition * 0.5 + 0.5;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

    /** 背景文案：竖向渐变 + 暗角 + 台面 + 接触阴影（D6 的「背景」「台面」两行）。 */
    val BACKGROUND_FRAGMENT = """#version 300 es
precision mediump float;

in vec2 vUv;
out vec4 outColor;

uniform vec3 uTopColor;
uniform vec3 uBottomColor;
uniform vec3 uTableColor;
uniform float uTableHeightRatio;
uniform float uTableStrength;
uniform float uVignetteCenter;
uniform float uVignetteCorner;
uniform float uVignetteStart;
uniform float uVignetteEnd;
uniform float uShadowAlpha;
uniform float uShadowCenterY;
uniform float uShadowRadiusX;
uniform float uShadowRadiusY;

void main() {
    vec3 color = mix(uBottomColor, uTopColor, vUv.y);

    // 摄影棚暗角：中心稍亮、四角稍暗
    float r = length((vUv - vec2(0.5, 0.52)) * vec2(1.0, 0.85));
    color *= mix(uVignetteCenter, uVignetteCorner, smoothstep(uVignetteStart, uVignetteEnd, r));

    // 台面：屏幕下方一条更暖更暗的柔和渐变（越靠底越暗）
    float table = smoothstep(1.0 - uTableHeightRatio, 1.0, 1.0 - vUv.y);
    color = mix(color, uTableColor, table * uTableStrength);

    // 胡萝卜正下方的椭圆接触阴影
    vec2 d = vec2(
        (vUv.x - 0.5) / uShadowRadiusX,
        (vUv.y - uShadowCenterY) / uShadowRadiusY
    );
    color *= 1.0 - uShadowAlpha * (1.0 - smoothstep(0.35, 1.0, length(d)));

    outColor = vec4(color, 1.0);
}
"""
}
