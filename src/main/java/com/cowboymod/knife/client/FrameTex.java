package com.cowboymod.knife.client;

/**
 * 逐帧贴图（纵向长条图集）的播放参数（3.4.72）。
 *
 * <p>Blockbench 把动画贴图烘成「一列 N 帧」的长条 PNG（宽 = uv 宽，高 = uv 高 × N），
 * 运行时靠给 uv 的 v 加 {@code frame / N} 来换帧——烘焙脚本已把 uv 除成
 * {@code v / (uv_h × N)}，所以这里只需要算偏移。
 *
 * <p>帧数必须由皮肤显式写死：Blockbench 的 {@code image_height / uv_height} 对
 * 2× 像素画（如 {@code Midas_sword_bluepurple} 64×64 / uv 32×32）会误判成两帧。
 *
 * @param frames 帧数（≥1）
 * @param fps    帧率（源 bbmodel 的 {@code textures[].fps}）
 */
public record FrameTex(int frames, float fps) {

    /** 该时刻应加的 v 偏移（{@code frame / frames}，落在 {@code [0,1)}）。 */
    public float vOffset(double seconds) {
        if (frames <= 1 || fps <= 0.0F) return 0.0F;
        long frame = (long) Math.floor(seconds * fps) % frames;
        if (frame < 0) frame += frames;
        return frame / (float) frames;
    }

    /** 一轮的秒数（0 = 不循环）。 */
    public float period() {
        return frames <= 1 || fps <= 0.0F ? 0.0F : frames / fps;
    }
}
