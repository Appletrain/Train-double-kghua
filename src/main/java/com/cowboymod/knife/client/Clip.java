package com.cowboymod.knife.client;

import net.minecraft.resources.ResourceLocation;

/**
 * 一段「该画哪个模型 + 画在什么时刻」。
 *
 * <p>{@code time} 单位是秒，直接喂给 {@link com.kghua.npcai.data.NpcModelData#sampleTrack}；
 * 只对 once 段做 clamp，loop 段由调用方按段长取模。
 */
public record Clip(ResourceLocation model, float time) {}
