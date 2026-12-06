#version 150

#moj_import <fog.glsl>

// K卡闪卡片元着色器：GLSL 自网站 viewer（app.bundle.js frontFragment/edgeFragment/backFragment）逐函数移植。
// 10-09 批次补齐「专属炫彩」（uFinish≈4，三代青苹果）：film 炫彩分支 + polyCycle 多色边环 +
// edgeFilm（边环复用），ui 侧 uniform 由 KcardHoloRenderer.setExclusiveUniforms 照网站装配。
// rim 相关（uRim* uniform 与 rimLight/rimFilm）刻意不移植：无调用点会被 GLSL 优化掉，
// 徒增每次加载的 "could not find uniform" 警告；将来补角色遮罩层时按网站原文再加。
// 10-10 星光批：正面新增游戏侧自定「星光」层（慢速飘动+独立闪烁的四芒星；色=uStarColor）。
// 与 Δ 机制零耦合——烘焙底图/死正参考都不含新星，主函数里直接叠加即可。
//
// 底图 = 网站死正视烘焙图（正对即网站观感）。动态层采用 Δ 法：
//     输出 = 烘焙图 + shade(当前视角, t) − shade(死正视角, 0)
// 参考点必须是「死正 + t=0」——与烘焙时刻逐位一致：base 内烘死的星点/箔层被精确抵消，
// 换成按当前时间/视角实时计算的活层；t=0 ∧ 死正 ∧ 不摆动 时 Δ≡0（输出==底图）。
// 星野层（Sampler3）按网站参数完整还原：un-mix/re-mix 逆合成（星点可漂移/视差滑动）+
// 层内 film*sweep*.08 活高光。已知省略项（无法从单张烘焙图还原，均为低对比细节）：
//   · 分层视差 subject/bg 层位移——卡面图案保持稳定，观感更干净（fx 视差已实现）；
//   · 文字遮罩（网站最后的 text 覆盖步骤）——Δ 会轻微作用于文字像素；
//   · 卡面描边线亮光（依赖未导出的 tLine 图）；
//   · 专属炫彩的角色轮廓三色描边（frontFragment 里用 tSubject 的 alpha 邻域取轮廓，
//     游戏端没有独立角色遮罩层——轮廓已烙进烘焙图，无法从单张图还原 alpha 邻域）。

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;
uniform sampler2D Sampler2;
uniform sampler2D Sampler3;   // 星野层 effects_legendary（仅正面采样；uHasFx=0 时贡献为零）

uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

uniform vec3 uView;       // 相机在卡片本地空间的单位向量（正对 = (0,0,1)，与网站死正一致）
uniform float uTime;      // 秒
uniform float uFoil;      // silver=0.3 gold=0.6 pearl=0.9（与网站 card-config 一致）
uniform float uFinish;    // pearl=0 silver=1 gold=3 exclusive=4（与网站 uniform 映射一致）
uniform float uBackStyle; // white=0 black=1 gold=2 rainbow=3
uniform float uPass;      // 0=正面 1=背面 2=侧边
uniform float uAlphaCut;  // 0=不裁剪（侧边），0.5=镂空裁剪（正/背面）
uniform float uSwing;     // 1 = 死正自动缓摆（GUI/第一人称）；0 = 纯死正（页面/展示框/第三人称）
uniform float uHasFx;     // 1 = 星野层可用（Sampler3 有效）；0 = 关闭
uniform float uDrift;     // 1 = 星点漂移动画（缓慢流动+局部起伏）；0 = 静止（config starDrift 可关）
uniform float uFxAdd;     // 1 = 掷出特效（星芒/光点贴图层）纯加色叠加；0 = 关（旧代 un-mix 路径/无特效实例）
uniform float uProceduralStars; // 1 = 程序化星光层；旧代恒 1（保持观感），三代仅「星芒」实例 1，其余 0

// 专属炫彩（uFinish≈4，三代青苹果；非炫彩卡为死值不读）：膜双色 + 边环 2~4 色 + 描边色。
// uExMix 网站虽装配但 shader 零使用 → 不实现。
uniform vec3 uExColor;    // 膜主色（网站 uExColor）
uniform vec3 uExColor2;   // 膜副色（缺省=主色）
uniform vec3 uEdgeA;
uniform vec3 uEdgeB;
uniform vec3 uEdgeC;
uniform vec3 uEdgeD;      // 边环四槽（uEdgeCount 选 2/3/4 色循环）
uniform float uEdgeCount;
uniform vec3 uStarColor;  // 星光色（rim→非黑 edge→配色→暖金兜底；10-10 星光批，KcardHoloRenderer 装配）

in float vertexDistance;
in vec4 vertexColor;
in vec4 lightMapColor;
in vec4 overlayColor;
in vec2 texCoord0;

out vec4 fragColor;

// 网站烘焙时的相机位置 (0,0,20) → uView = (0,0,1)
const vec3 DEAD_VIEW = vec3(0.0, 0.0, 1.0);

// 星点网格：LEGACY 必须与网站烘焙时逐字一致（dead 参考靠它精确抵消底图里的冻结星点）；
// GRID 为游戏内重校准值——原 480×720 格在 512×768 贴图上≈1 texel，游戏内呈亚像素噪点不可见。
// FLK_GRID/FLK_KEEP/FLK_FREQ 由 tools/preview_kcard_shader.py 离线扫描定标。
const vec2 FLK_GRID_LEGACY = vec2(480., 720.);
const vec2 FLK_GRID = vec2(96., 144.);
const float FLK_KEEP = .994;
const float FLK_FREQ = .6;

// 死正自动缓摆：等效网站首页 hero 的 ±13° 自动摇摆（tan13°≈0.23），多正弦、周期 10–20s。
const float SWING_AMP = .23;

// 星野层漂移（整体流动 + 空间相干低频起伏；用户拍板「缓慢飘动、不僵硬」）。
// 只作用于 fx 星野采样坐标（大颗柔和星点随视差+漂移滑动）；film/sweep/edge/flake 位置不动。
// 铁律：位移在 t=0 逐位为 0 —— dead 参考（t=0）与 G1 基准门（死正·t0）均不受影响。
const float DRIFT_FLOW_SPD = .009;      // 整体流速（卡宽/秒，横穿全卡 ≈110s）
const float DRIFT_WAVE_AMP = .024;      // 局部起伏最大位移（≈12px @512）
const float DRIFT_WAVE_FREQ = .40;      // 起伏角频率（周期 ≈16s）
const float DRIFT_NOISE_SCALE = 2.7;    // 相位场空间尺度（越大相邻差异越碎）

// 网站 frontFragment 给星野层的分层视差：parallax(uv, uFxDepth=.14) → uv + uView.xy/max(|z|,.4)*.014。
const float FX_PARALLAX = .014;

// —— 星光层（10-10 用户口径：光点要有飘动动画、外形改星光、颜色随角色描边色）——
// 每格一颗；格内 hash 定星位/大小/相位/漂移方向；漂移 fract 环绕 + 近缘淡出防跨格跳变；
// uDrift=0（config 关闭）时只闪不飘。STAR_* 实机可调。
const vec2  STAR_GRID  = vec2(16., 24.);  // 星点密度（列×行；格近似正方随卡 2:3）
const float STAR_DRIFT = .04;             // 漂移速度（格宽/秒；横穿一格 ≈25s）
const float STAR_TWINK = 1.6;             // 闪烁角频率基准（rad/s；每星倍率 0.6~1.4）
const float STAR_GAIN  = .6;              // 亮度总增益

float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }

vec3 spectrum(float phase) { return .66 + .25 * cos(6.28318 * (phase + vec3(0., .33, .67))); }

// 只有 "original"（uFinish≈2）关闭烫色；pearl/silver/gold 全部启用。
float strength() { return abs(uFinish - 2.0) < 0.05 ? 0. : uFoil; }

vec3 film(vec2 uv, vec3 view) {
    float phase = uv.x * .85 + uv.y * .55 + view.x * 1.5 - view.y * .9;
    if (uFinish > 3.5) {
        // 专属炫彩：与珠光/烫金同一条随视角流动的膜，只换色板。
        // 深色压底，主色↔白随观察角度游走，不使用任何时间动画或固定图案（网站原文）。
        float hi = 0.5 + 0.5 * sin(phase * 6.28318);
        float glint = 0.5 + 0.5 * cos((phase + 0.25) * 6.28318);
        vec3 deep = mix(uExColor, uExColor2, .35);
        vec3 mid = mix(uExColor2, vec3(.97, .97, .99), .25 + .45 * hi);
        return mix(deep * .85, mid, .30 + hi * .45 + glint * .25);
    }
    if (uFinish > 2.5) {
        // 烫金：随视角偏移的暖金箔层。
        float hi = 0.5 + 0.5 * sin(phase * 6.28318);
        float glint = 0.5 + 0.5 * cos((phase + 0.25) * 6.28318);
        vec3 deep = vec3(.72, .50, .20);
        vec3 bright = vec3(1.00, .90, .60);
        return mix(deep, bright, hi * .7 + glint * .3);
    }
    vec3 color = spectrum(phase);
    return mix(color, vec3(dot(color, vec3(.2126, .7152, .0722))), step(.5, uFinish));
}

float sweep(vec2 uv, vec3 view) {
    return pow(.5 + .5 * sin((uv.x * .72 + uv.y * .45 + view.x * 1.2 + view.y * .6) * 6.283), 10.);
}

// 多色平滑循环（2-4 色），相位随观察角度流动；count 之外的入参不参与（网站原文）。
vec3 polyCycle(vec2 uv, float count, vec3 c0, vec3 c1, vec3 c2, vec3 c3, vec3 view) {
    float phase = uv.x * .85 + uv.y * .55 + view.x * 1.5 - view.y * .9;
    float n = count < 2.5 ? 2.0 : (count < 3.5 ? 3.0 : 4.0);
    float t = fract(phase * 1.15);
    float seg = t * n;
    int i = int(floor(seg));
    float f = fract(seg);
    f = f * f * (3.0 - 2.0 * f);
    if (n < 2.5) return i == 0 ? mix(c0, c1, f) : mix(c1, c0, f);
    if (n < 3.5) {
        if (i == 0) return mix(c0, c1, f);
        if (i == 1) return mix(c1, c2, f);
        return mix(c2, c0, f);
    }
    if (i == 0) return mix(c0, c1, f);
    if (i == 1) return mix(c1, c2, f);
    if (i == 2) return mix(c2, c3, f);
    return mix(c3, c0, f);
}

// 卡缘/侧边：边框使用配置原色（支持 2-4 色）。非炫彩卡逐位等价原 film()。
vec3 edgeFilm(vec2 uv, vec3 view) {
    if (uFinish > 3.5) return polyCycle(uv, uEdgeCount, uEdgeA, uEdgeB, uEdgeC, uEdgeD, view);
    return film(uv, view);
}

// 浮点星点（frontFragment 原文）；grid 可换以适配游戏内显示尺寸。
float flake(vec2 uv, vec3 view, float time, vec2 grid) {
    vec2 cell = floor(uv * grid);
    return step(FLK_KEEP, hash(cell)) * pow(.5 + .5 * sin(hash(cell + 8.) * 30. + view.x * 20. + time * FLK_FREQ), 10.);
}

// 四芒星形状：格内相对坐标 d（格=1）→ 十字双芒 + 星核；尖端 ≈0.27 格，中心饱和到 1。
float starShape(vec2 d) {
    vec2 a = abs(d);
    float cross2 = max(exp(-a.x * 11. - a.y * 5.), exp(-a.y * 11. - a.x * 5.));
    float core = exp(-dot(d, d) * 110.);
    return min(1., cross2 * .85 + core * .55);
}

// 星光场：每格一颗，慢速飘动 + 独立闪烁，返回 0~1 强度（颜色由调用方乘 uStarColor）。
float stars(vec2 uv, float time) {
    vec2 g = uv * STAR_GRID;
    vec2 id = floor(g);
    vec2 f = fract(g);
    float h1 = hash(id);
    float h2 = hash(id + 7.7);
    float h3 = hash(id + 3.9);
    float h4 = hash(id + 13.3);
    vec2 pos = vec2(h1, h2);
    if (uDrift > .5) {
        vec2 dir = normalize(vec2(h4 - .5, h2 - .5) + 1e-3);
        pos += dir * (STAR_DRIFT * time * (.5 + h4));
    }
    pos = fract(pos);
    float edgeFade = smoothstep(0., .2, min(min(pos.x, 1. - pos.x), min(pos.y, 1. - pos.y)));
    if (edgeFade < .004) return 0.;
    float tw = pow(.5 + .5 * sin(time * STAR_TWINK * (.6 + .8 * h3) + h1 * 6.2831), 3.);
    return starShape(f - pos) * tw * edgeFade * (.7 + .6 * h2);
}

// 星野层采样偏移 = 网站分层视差 + 缓慢漂移（整体流动 + 局部起伏）：
//   ① 视差 = view.xy / max(|view.z|,.4) * FX_PARALLAX（死正为 0，与网站同一公式）；
//   ② 整体流动 = 方向(缓慢旋转) × 速度(轻微呼吸) × t（t=0 自然为 0）；
//   ③ 局部起伏 = 差形式 A·(sin(ωt+φ) − sin(φ))，φ 取 uv 上低频 value noise——
//      t=0 时同表达式同输入相减、逐位恒 0（G1 基准门不受影响）；相邻星点近乎同相、
//      远端错开 → 整片星野缓慢流淌而不整齐划一。
// (死正, t=0) → 逐位 (0,0)：dead 参考把星点采回烘焙时死正位置，Δ 恒等。
vec2 fxOffset(vec2 uv, vec3 view, float t) {
    vec2 par = view.xy / max(abs(view.z), .4) * FX_PARALLAX;
    if (uDrift < .5) return par;
    float ang = 1.9 + .4 * sin(t * .037);
    vec2 flow = vec2(cos(ang), sin(ang)) * (DRIFT_FLOW_SPD + .004 * sin(t * .049 + 1.7)) * t;
    vec2 lp = uv * DRIFT_NOISE_SCALE + vec2(13.1, 7.7);
    vec2 li = floor(lp);
    vec2 lf = lp - li;
    lf = lf * lf * (3. - 2. * lf);
    float ph = 6.28318 * mix(
        mix(hash(li), hash(li + vec2(1., 0.)), lf.x),
        mix(hash(li + vec2(0., 1.)), hash(li + vec2(1., 1.)), lf.x), lf.y);
    vec2 dir = vec2(sin(ph * 1.7), cos(ph * 1.3));
    vec2 wave = dir * DRIFT_WAVE_AMP * (sin(t * DRIFT_WAVE_FREQ + ph) - sin(ph));
    return par + flow + wave;
}

// 正面效果栈（frontFragment 的形态，base 用烘焙图代替网站的分层合成）。
vec3 shadeFront(vec3 base, vec2 uv, vec3 view, float time, vec2 flkGrid, float hasFx) {
    vec3 foil = film(uv, view);
    float amount = strength();
    float goldBoost = uFinish > 2.5 ? 1.7 : 1.0;

    // —— 星野层（网站顺序：fx mix 在光箔栈之前；uRelief=0 → 混合系数 = fx.a·uHasFx）——
    // 网站里 tEffects 是独立渲染的层（星点本体 + 层内 film*sweep*strength*.08 活高光），
    // 以 over 方式混进底图。烘焙图把星点烙在了死正位置、随视差滑动的偏移也没烘进去；
    // 要让星点按视差+漂移动起来，先按死正参数逆合成（un-mix）解出星点之下的画面，
    // 再按活层偏移（视差 + 慢漂移）重新合成（re-mix，采样环绕 fract）。
    // (死正,t=0) 时偏移逐位 (0,0) → un-mix 与 re-mix 逐位互逆 → 恒等（G1 门）。
    vec2 fxo = fxOffset(uv, view, time);
    vec4 fxD = texture(Sampler3, fract(uv + fxOffset(uv, DEAD_VIEW, 0.0)));
    vec4 fxL = texture(Sampler3, fract(uv + fxo));
    float aD = fxD.a * hasFx;
    float aL = fxL.a * hasFx;
    vec3 tintD = film(uv, DEAD_VIEW) * sweep(uv, DEAD_VIEW) * amount * .08;
    vec3 tintL = film(uv, view) * sweep(uv, view) * amount * .08;
    vec3 col = (base - (fxD.rgb + tintD) * aD) / max(1. - aD, .09);
    col = max(col, base * .12);          // 逆合成防负：星核处底图采样误差会被 1/(1-a) 放大趋负
    col = mix(col, fxL.rgb + tintL, aL);

    float luminance = dot(col, vec3(.2126, .7152, .0722));
    float band = sweep(uv, view);
    // 边缘保护（展示屏反馈：特定角度下宽光带扫过边框像一层遮罩糊住卡片边边）：
    // 实测扫光带低谷恰好压在边框 rail 区（uv≈0.07-0.09）→ 外缘 5.5% 内动态衰减 85%，
    // 5.5%→16% 平滑恢复，卡面主体照常扫动；边框始终停在烘焙观感。
    // 该系数在 cur/dead 两侧同式求值，t=0/死正仍逐位抵消（G1 门不受影响）。
    float dyn = 1. - (1. - smoothstep(.055, .16, min(min(uv.x, 1. - uv.x), min(uv.y, 1. - uv.y)))) * .85;
    // 箔层随卡片本地视线方向变化；黑色印刷保持可读。
    col *= 1. - amount * .21 * (1. - foil) * (.2 + band * .8) * dyn;
    col += foil * amount * band * goldBoost * (.065 + .11 * (1. - luminance)) * dyn;
    float edge = 1. - smoothstep(.015, .06, min(min(uv.x, 1. - uv.x), min(uv.y, 1. - uv.y)));
    // 边框 rail：炫彩卡走配置 2~4 色边环（edgeFilm），其余卡逐位等价原 film。
    col = mix(col, edgeFilm(uv, view) * .75 + .21, edge * amount * (uFinish > 2.5 ? .42 : .3));
    // flake 星点（网站原文位置：edge 描边之后）；漂移只作用于上面的星野层，此处保持原位。
    col += foil * flake(uv, view, time, flkGrid) * amount * .13;
    // 专属炫彩的角色轮廓三色描边（frontFragment 的 uFinish>3.5 段）在此省略：它依赖 tSubject 的
    // alpha 邻域取轮廓，游戏端没有独立角色遮罩层（轮廓已烙进烘焙图），见文件头省略项说明。
    return col;
}

// 背面效果栈（backFragment）。艺术层已烙进烘焙图，此处只还原 film/sweep 的视角响应。
vec3 shadeBack(vec3 base, vec2 uv, vec3 view) {
    vec3 foil = film(uv, view);
    // 炫彩背面始终混入高强度虹彩，不跟烫色的光泽开关；其余只带轻微光泽。
    float iri = uBackStyle > 2.5 ? (uFinish < 0.5 ? .58 : .46) : strength() * .055;
    float add = uBackStyle > 2.5 ? .16 : .05;
    vec3 col = mix(base, foil, iri);
    col += foil * sweep(uv, view) * add;
    return col;
}

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    if (tex.a < uAlphaCut) discard;

    // 死正自动缓摆：GUI/第一人称下让视线缓慢游走（等效网站首页 hero 自动摇摆），
    // 卡片静止时箔层/扫光/星点也活着；页面/地面/展示框/第三人称由真实相机运动驱动（uSwing=0）。
    vec3 view = uView;
    if (uSwing > 0.5) {
        float sy = sin(uTime * .42) * .6 + sin(uTime * .191 + 1.7) * .4;
        float sp = sin(uTime * .31 + .9) * .7 + sin(uTime * .143 + 2.6) * .3;
        view = normalize(uView + vec3(sy * SWING_AMP, sp * SWING_AMP * .8, 0.));
    }

    // 背面效果坐标相对正面 x 镜像（与网站背面 vUv 语义一致）。
    vec2 e = uPass > 0.5 ? vec2(1.0 - texCoord0.x, texCoord0.y) : texCoord0;

    vec3 col;
    if (uPass > 1.5) {
        // 侧边：网站 edgeFragment，无底图、无视角 Δ（炫彩卡走 2~4 色边环 edgeFilm）。
        col = mix(vec3(.66, .69, .67), edgeFilm(e, view) * .6 + .35, strength() * .7);
    } else {
        vec3 base = tex.rgb;
        vec3 cur = uPass > 0.5 ? shadeBack(base, e, view) : shadeFront(base, e, view, uTime, FLK_GRID, uHasFx);
        // 参考点 = (死正, t=0)：与烘焙时刻逐位一致，base 里的冻结星点/箔层被精确抵消。
        vec3 dead = uPass > 0.5 ? shadeBack(base, e, DEAD_VIEW)
                                : shadeFront(base, e, DEAD_VIEW, 0.0, FLK_GRID_LEGACY, uHasFx);
        col = base + cur - dead;
        // 特效层（10-10 批次九：三代传说抽出时掷出 star/dot，实例级；仅正面）：
        // ① 掷出星的贴图层：三代烘焙底图与死正参考均不含此层 → 独立加色叠加、不参与 Δ
        //    （若走 Δ，漂移后「旧位置的亮斑」会被减成暗影）。星芒静止（只随视角视差）、
        //    光点随时间漂移（均由 uDrift 经 fxOffset 分派）；亮度随烫色 strength（同 un-mix 路径的层内活高光）。
        if (uPass < 0.5 && uFxAdd > .5) {
            vec4 fxA = texture(Sampler3, fract(e + fxOffset(e, view, uTime)));
            vec3 tintA = film(e, view) * sweep(e, view) * strength() * .08;
            col += (fxA.rgb + tintA) * fxA.a;
        }
        // ② 程序化星光层：旧代恒开（保持观感）；三代「星芒」实例开 = 一闪一闪；光点/无特效实例关。
        // 亮度随烫色档位（金/银/珠/炫各有基础）；颜色 = uStarColor（角色描边色；旧代卡暖金）。
        if (uPass < 0.5 && uProceduralStars > .5) {
            col += uStarColor * (stars(e, uTime) * (.35 + .65 * strength()) * STAR_GAIN);
        }
    }

    // 骨架顺序照原版 rendertype_entity_solid.fsh（overlay 混合方向注意：overlay 在前、color 在后）
    col *= vertexColor.rgb * ColorModulator.rgb;
    col = mix(overlayColor.rgb, col, overlayColor.a);
    col *= lightMapColor.rgb;

    fragColor = linear_fog(vec4(clamp(col, 0., 1.), 1.), vertexDistance, FogStart, FogEnd, FogColor);
}
