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

    /** 胡萝卜的顶点着色器：法线只做旋转（模型矩阵无缩放以外的变形）。 */
    val CARROT_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aMaterial;

uniform mat4 uModelViewProjection;
uniform mat4 uModel;
uniform mat3 uNormalMatrix;

out vec3 vWorldPosition;
out vec3 vNormal;
out vec2 vUv;
out float vMaterial;

void main() {
    vec4 world = uModel * vec4(aPosition, 1.0);
    vWorldPosition = world.xyz;
    vNormal = uNormalMatrix * aNormal;
    vUv = aUv;
    vMaterial = aMaterial;
    gl_Position = uModelViewProjection * vec4(aPosition, 1.0);
}
"""

    /** 胡萝卜的片元着色器（D6 全表 + D5 削开处的凹陷 / 湿润）。 */
    val CARROT_FRAGMENT = """#version 300 es
precision highp float;

in vec3 vWorldPosition;
in vec3 vNormal;
in vec2 vUv;
in float vMaterial;

uniform sampler2D uSkin;
uniform sampler2D uFlesh;
uniform sampler2D uPeelMask;

// 本根的贴图采样偏移（按 seed 变，CPU 侧 CarrotRenderer3D.uvOffset）。
// **只作用于表皮与果肉两张图，不作用于掩码**：掩码与几何是同一套 uv，挪了削口位置就漂了。
uniform vec2 uTextureUvOffset;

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
uniform float uFleshBumpScale;
uniform float uFleshDetailScale;
uniform float uStemSpecScale;
uniform float uRimGain;
uniform float uRimPower;
uniform float uVerticalShadeLow;
uniform float uVerticalShadeEdgeLo;
uniform float uVerticalShadeEdgeHi;
uniform float uHalfExtentY;

uniform vec2 uTexelSize;
uniform float uBumpStrength;
uniform float uBumpLod;
uniform float uBumpTexelStep;
uniform float uBumpSwirlMaxDeg;
uniform float uSkinDetailGain;
uniform float uSkinDetailLod;
uniform float uSkinFineGain;
uniform float uSkinFineLod;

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

float luminance(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

// 伪高度用**与 albedo 同一条双尺度压缩**（D4-B 的硬要求）：
// 「色差平了、法线还尖」是最难看的一种错配——表面被压成浅色平板，法线还在刻深沟。
// 三级取样：mip7（≈128 texel 大尺度基线）+ mip4（≈16 texel 中尺度）+ bumpLod（细节起伏）。
float compressedSkinHeight(vec2 uv) {
    float h7 = luminance(textureLod(uSkin, uv, uSkinFineLod).rgb);
    float h4 = luminance(textureLod(uSkin, uv, uSkinDetailLod).rgb);
    float hr = luminance(textureLod(uSkin, uv, uBumpLod).rgb);
    return h7 + (h4 - h7) * uSkinFineGain + (hr - h4) * uSkinDetailGain;
}

void main() {
    vec3 N = normalize(vNormal);
    float isStem = clamp(vMaterial, 0.0, 1.0);

    // 表皮 / 果肉的采样坐标 = 几何 uv + 本根种子偏移。
    // 两张图共用这一个偏移：只挪一张，削开处的颜色分界就会与掩码错位（看起来像没削开）。
    vec2 texUv = vUv + uTextureUvOffset;

    // ---- 削开处（D4.2 / 6.1）：掩码是唯一真值，与两张贴图同一套 uv，无任何 repeat 换算 ----
    // 两种读取同一份掩码：
    //  · mCenter → f：**照 spec 的 0.34 / 0.50** 混合表皮与果肉，颜色分界保持原口径；
    //  · maskSoft（5 抽样）→ 环带与凹陷的坡度。原因：真实拖动是几十个重叠笔刷，掩码在削口处
    //    饱和成阶跃，0.34–0.50 这条窗口只剩 1 个 texel（屏上 3px），环带 f(1−f) 与凹陷坡
    //    都被挤进 1 个像素，画面上读不出「削掉一层」。用摊到 ~5 texel 的软掩码做环带的
    //    门函数与坡度来源，亮边 / 暗边才有 12–15px 的宽度可看；颜色分界仍然是 1–2px 的锐边
    //    （D5.3 明确接受，6.2 的「相邻跳变 ≤3px」也按锐边判）。
    vec2 neighbour = uMaskTexelSize * uPeelDentNeighborTexels;
    float mCenter = texture(uPeelMask, vUv).r;
    float mUp = texture(uPeelMask, vUv + vec2(neighbour.x, 0.0)).r;
    float mUm = texture(uPeelMask, vUv - vec2(neighbour.x, 0.0)).r;
    float mTp = texture(uPeelMask, vUv + vec2(0.0, neighbour.y)).r;
    float mTm = texture(uPeelMask, vUv - vec2(0.0, neighbour.y)).r;
    float maskSoft = 0.4 * mCenter + 0.15 * (mUp + mUm + mTp + mTm);
    // 环带用**更宽**的一圈软掩码（[RenderTuning.PEEL_RING_NEIGHBOR_TEXELS] = 2 texel）：
    // 1 texel 时 band 只有 2 texel 宽，峰过一道 5px 平滑就没了（实测亮峰 1.024×、边带 8.0px，
    // 都贴着判据边）。坡仍用上面那条 1 texel 的窄掩码 —— 坡要窄、两道棱要宽。
    vec2 ringNeighbour = uMaskTexelSize * uPeelRingNeighborTexels;
    float maskRing = 0.4 * mCenter + 0.15 * (
        texture(uPeelMask, vUv + vec2(ringNeighbour.x, 0.0)).r +
        texture(uPeelMask, vUv - vec2(ringNeighbour.x, 0.0)).r +
        texture(uPeelMask, vUv + vec2(0.0, ringNeighbour.y)).r +
        texture(uPeelMask, vUv - vec2(0.0, ringNeighbour.y)).r
    );

    float f = smoothstep(uPeelEdgeLo, uPeelEdgeHi, mCenter);
    f *= 1.0 - isStem;   // 蒂盘不参与削开混合

    // 顶端 / 末端圆头是「切口」：真胡萝卜削掉缨之后，断面本来就是浅色果肉，不是橘皮。
    // 这两块（`vUv.y` 落在 CAP_UV_SPAN=0.03 内）笔刷够不到极点、覆盖率也不统计（侧面带外），
    // 不处理就会出现「顶端一圈橘皮 + 末端一圈橘皮」，玩家读作「还有皮没削完」（实测反馈）。
    float capZone = 1.0 - smoothstep(0.030, 0.052, min(vUv.y, 1.0 - vUv.y));
    f = max(f, capZone * (1.0 - isStem));

    // ---- 表皮双尺度压缩（D4-B）：albedo 与伪高度走同一条算子 ----
    // 上一轮只有「细尺度」一级（压向 mip4），所以 33px 判据过了、120px 判据惨：木纹的能量集中在
    // 16–128 texel 的**宽软条带**上（屏上 ≈230px），那一级碰不到。本批再加一级大尺度去势：
    //     alb = lo7 + (lo4 − lo7)·FINE + (raw − lo4)·DETAIL
    // lo7 是「整块区域的平均色」，把它当基线就没有大尺度斑块可看了；剩下的中频按 FINE 压、
    // 高频按 DETAIL 压，所以既不是大理石板、也不是塑料管。
    // 果肉走**同一个算子**（两张图同尺寸同 uv，纤维走向一致），否则削口内外是两套质感。
    vec3 lod7 = textureLod(uSkin, texUv, uSkinFineLod).rgb;
    vec3 lod4 = textureLod(uSkin, texUv, uSkinDetailLod).rgb;
    vec3 rawSkin = texture(uSkin, texUv).rgb;
    vec3 skinAlbedo = lod7 + (lod4 - lod7) * uSkinFineGain + (rawSkin - lod4) * uSkinDetailGain;

    vec3 fleshLod7 = textureLod(uFlesh, texUv, uSkinFineLod).rgb;
    vec3 fleshLod4 = textureLod(uFlesh, texUv, uSkinDetailLod).rgb;
    vec3 rawFlesh = texture(uFlesh, texUv).rgb;
    // 果肉的细尺度按 [RenderTuning.FLESH_DETAIL_SCALE] 收：削开面比带皮面平，
    // 而且细节一多，逐像素 sat / R/G 的尾巴会越过果肉分类的上界（见该常量注释）。
    vec3 fleshAlbedo = fleshLod7 + (fleshLod4 - fleshLod7) * uSkinFineGain
        + (rawFlesh - fleshLod4) * (uSkinDetailGain * uFleshDetailScale);

    vec3 albedo = mix(skinAlbedo, fleshAlbedo, f);
    albedo *= albedo;   // sRGB → 线性（gamma 2.0 近似，与末尾 sqrt() 配对）

    // aMaterial = 1 的顶点是蒂盘：换成绿褐色 #6E7B3A，并让镜面增益 ×0.35（干蒂盘不出油亮高光）
    vec3 stemAlbedo = uStemAlbedo * uStemAlbedo;
    albedo = mix(albedo, stemAlbedo, isStem);
    float specScale = mix(1.0, uStemSpecScale, isStem);

    // ---- 伪高度 bump：贴图亮度当高度场，走**同一条双尺度压缩**后取一阶差分 ----
    // 差分方向不再固定「+4 texel 沿 u / 沿 v」：切向 T 在切线平面内随 v 从 0° 拧到 25°（D4-C）。
    // 压对比只会改幅度、不改形状，ρ(400) 一点都不会降；把走向缓慢拧动才是打破纵向重复的办法，
    // 同一根纵向纤维在 400px 之外不再是同一套斑纹。
    float swirl = radians(uBumpSwirlMaxDeg) * vUv.y;
    vec2 swirlDir = vec2(cos(swirl), sin(swirl));
    vec2 texelStep = uTexelSize * uBumpTexelStep;
    vec2 stepTangential = vec2(swirlDir.x, swirlDir.y) * texelStep;
    vec2 stepAxial = vec2(-swirlDir.y, swirlDir.x) * texelStep;

    float hC = compressedSkinHeight(texUv);
    float hU = compressedSkinHeight(texUv + stepTangential);
    float hV = compressedSkinHeight(texUv + stepAxial);
    // 差分两端都已是压缩后的高度，**不再**额外乘 DETAIL（否则等于压两次，起伏会被抹平）
    vec2 slope = vec2(hU - hC, hV - hC);

    vec3 up = abs(N.y) > 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
    vec3 tangent = normalize(cross(up, N));
    vec3 bitangent = normalize(cross(N, tangent));
    // 果肉那份坡度压 15%（FLESH_BUMP_SCALE）：削开面比带皮面平一点，但纤维走向照样看得见
    N = normalize(N - (tangent * slope.x + bitangent * slope.y)
        * (uBumpStrength * mix(1.0, uFleshBumpScale, f)));

    // ---- 凹陷（D5.1）：掩码邻居采样求斜率 + 解析切空间 ----
    // 不用 dFdx/dFdy：导数在 silhouette 与 MSAA 边缘产生 2x2 quad 噪声，强度随分辨率漂移；
    // 掩码本来就是纹理，邻居采样天然是「预计算的邻居」。
    vec2 grad = vec2(mUp - mUm, (mTp - mTm) * uPeelDentVScale) / (2.0 * uPeelDentNeighborTexels);
    // 坡度当量有上界：饱和区内 grad = 0（果肉是平的），只有削口一圈有坡；
    // 反复削让边界变锐时 steep 只会顶到 1.0，不会越削越深（D5.3）
    float steep = smoothstep(0.0, uPeelDentSlopeRef, length(grad));
    if (steep > 0.0) {
        vec2 dir = normalize(grad);
        N = normalize(N - (tangent * dir.x + bitangent * dir.y) * (uPeelDentStrength * steep));
    }

    // ---- 光照 ----
    vec3 L = normalize(uKeyDirection);
    vec3 V = normalize(uCameraPosition - vWorldPosition);
    vec3 H = normalize(L + V);

    float ndl = max(dot(N, L), 0.0);
    float ndh = max(dot(N, H), 0.0);

    // 双层高光：窄的是「翻过去的一道亮」，宽的是蜡感底光。
    // 材质按 f 在表皮 / 果肉之间插值（D5.2）：果肉 120 次方 · 0.34 vs 表皮 70 次方 · 0.16
    // ——「更亮更集中」= 刚削开是湿的。两套系数必须同批改，只改一边会过曝或失湿。
    float specNarrowPow = mix(uSkinSpecNarrowPow, uFleshSpecNarrowPow, f);
    float specNarrowGain = mix(uSkinSpecNarrowGain, uFleshSpecNarrowGain, f);
    float specWidePow = mix(uSkinSpecWidePow, uFleshSpecWidePow, f);
    float specWideGain = mix(uSkinSpecWideGain, uFleshSpecWideGain, f);
    float spec = (
        pow(ndh, specNarrowPow) * specNarrowGain +
        pow(ndh, specWidePow) * specWideGain
    ) * step(0.0, dot(N, L)) * specScale;

    // 半球环境光：地面暖、天顶冷 → 圆柱侧面才有「转过去」的连续变化；地面色不染红是关键
    float hemi = 0.5 + 0.5 * N.y;
    vec3 ambient = mix(uHemiGround, uHemiSky, hemi);

    // 果肉的整体受光量（`uFleshLitScale`，**逐通道、含漫反射**）：
    // 单值缩放是无彩色的，压 luma 的同时 `mean(R−B)` 按同一比例掉 —— 而「亮度 ≤1.00× 表皮」
    // 与「R−B ≥0.75× 表皮」两条在 sat≈0.73 上解不出同时满足的单值（窗口只有 1% 宽）。
    // 压绿蓝、留红才能同时成立；物理上也对：削开是粗糙凹面，吃到的冷色环境光更少。
    // 镜面项不缩（削开面还是湿的）。
    vec3 lit = (ambient + uKeyColor * ndl * uDiffuseGain) * mix(vec3(1.0), uFleshLitScale, f);
    vec3 color = albedo * lit;
    color += uKeyColor * spec;

    // 削口环带（D6-B）：同一条 ring 拆成**两道不对称的边**。
    // 上一轮 `0.35·ndl − 0.20·(1−ndl)` 两项量级相近、在同一像素上互相抵消 → 一条几乎中性的带，
    // 扫描线单调、读不出「凹下去一层」。本批两项拆开并按 1.5 次方分配：
    //   背光侧（ndl→0）由 (1−ndl)^1.5→1 独占暗边，受光侧（ndl→1）由 ndl^1.5→1 独占亮边，
    //   中间互相抵消。暗边 0.42 是亮边 0.16 的 2.6× —— 暗边才是凹陷的观感来源，亮边只需一道窄棱。
    // 门函数用**软掩码**（窗口 0.08–0.62），环带才有 12–15px 宽；颜色分界仍走 f 的 0.34–0.50。
    float fRing = smoothstep(uPeelRingLo, uPeelRingHi, maskRing) * (1.0 - isStem);
    float ring = fRing * (1.0 - fRing);
    color += uKeyColor * ring * (
        uPeelEdgeLightGain * pow(ndl, 1.5) - uPeelEdgeDarkGain * pow(1.0 - ndl, 1.5)
    );

    // 边缘光：只提轮廓，不参与塑形
    float rim = pow(1.0 - max(dot(N, V), 0.0), uRimPower);
    color += uRimColor * rim * uRimGain;

    // 纵向明暗：顶部受光、末端自遮挡。分母引用 CarrotGeometry.halfExtentY（≥ 3.39），不写死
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
