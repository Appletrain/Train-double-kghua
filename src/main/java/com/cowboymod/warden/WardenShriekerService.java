package com.cowboymod.warden;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 幽匿尖啸体（方案 §14）：
 * - 用 {@link Display.BlockDisplay} 呈现原版幽匿尖啸体外观（无碰撞、无重力、无敌）；
 * - 只有放置者（监守者）客户端可见（客户端 DisplayRenderer mixin 过滤）；
 * - customName 写入 `western_cowboy:warden_shrieker:<ownerUuid>` 作为标记；
 * - 独立储存愤怒，不衰减、无上限，充能不包含监守者本人。
 */
public final class WardenShriekerService {
    private WardenShriekerService() {}

    /**
     * 商店购买：在脚下放置新尖啸体。
     * 3.4.43 用户口径：旧尖啸体消失，其储存愤怒的 50% 继承给新体（其余 50% 丢弃）。
     */
    public static void place(ServerPlayer warden) {
        WardenPlayerComponent comp = WardenPlayerComponent.get(warden);
        double inherited = comp.hasShrieker() ? comp.getShriekerAnger() * 0.5D : 0.0D;
        BlockPos pos = warden.blockPosition();
        discard(warden, comp);
        placeAt(warden, comp, pos, inherited);
    }

    /**
     * 在指定位置放置尖啸体（不负责移除旧实体、不发提示消息）。
     *
     * <p>{@code comp.setShrieker} 会把储存愤怒清零，所以继承值必须在其后叠加。
     */
    public static void placeAt(ServerPlayer warden, WardenPlayerComponent comp, BlockPos pos,
                               double initialAnger) {
        ServerLevel level = warden.serverLevel();
        // 放置面：半砖/台阶/耕地等只占半格高的方块要踩在顶面上，不能与方块重叠
        // （用户 10-19 口径：否则传送后脚底卡在方块里；同时镜头起点也随之抬高）。
        double baseY = supportTop(level, pos);

        Display.BlockDisplay display = new Display.BlockDisplay(EntityType.BLOCK_DISPLAY, level);
        display.setBlockState(Blocks.SCULK_SHRIEKER.defaultBlockState());
        display.setPos(pos.getX() + 0.5D, baseY, pos.getZ() + 0.5D);
        display.setNoGravity(true);
        display.noPhysics = true;
        display.setInvulnerable(true);
        display.setCustomName(Component.literal(WardenConstants.shriekerMarker(warden.getUUID())));
        display.setCustomNameVisible(false);
        level.addFreshEntity(display);

        comp.setShrieker(display.getUUID(), pos);
        if (initialAnger > 0.0D) comp.addShriekerAnger(initialAnger);
    }

    /** 移除尖啸体并清零储存愤怒。 */
    public static void discard(ServerPlayer warden, WardenPlayerComponent comp) {
        if (comp == null) return;
        if (comp.hasShrieker() && warden != null) {
            Entity entity = warden.serverLevel().getEntity(comp.getShriekerId());
            if (entity != null) entity.discard();
        }
        if (comp.hasShrieker()) comp.clearShrieker();
    }

    /**
     * 演出开始：立即移除尖啸体实体，但保留储存愤怒到演出结束结算。
     * 用户 2026-10-20 口径：「尖啸体在动画开始一瞬间就应该消失了」。
     */
    public static void detach(ServerPlayer warden, WardenPlayerComponent comp) {
        if (comp == null) return;
        if (comp.hasShrieker() && warden != null) {
            Entity entity = warden.serverLevel().getEntity(comp.getShriekerId());
            if (entity != null) entity.discard();
        }
        if (comp.hasShrieker()) comp.detachShrieker();
    }

    /** 尖啸体位置（实体优先，卸载时回退到记录方块坐标）。 */
    public static Vec3 center(ServerLevel level, WardenPlayerComponent comp) {
        if (comp == null) return null;
        if (comp.getShriekerId() != null && level != null) {
            Entity entity = level.getEntity(comp.getShriekerId());
            if (entity != null) {
                return new Vec3(entity.getX(), entity.getY() + 0.5D, entity.getZ());
            }
        }
        BlockPos pos = comp.getShriekerPos();
        if (pos == null) return null;
        double baseY = level != null ? supportTop(level, pos) : pos.getY();
        return new Vec3(pos.getX() + 0.5D, baseY + 0.5D, pos.getZ() + 0.5D);
    }

    /** 共鸣传送目标（脚底位置 = 尖啸体底座，贴合放置面顶面，避免卡进半砖）。 */
    public static Vec3 teleportTarget(ServerLevel level, WardenPlayerComponent comp) {
        BlockPos pos = comp.getShriekerPos();
        if (pos == null) return null;
        // 实体在附近时直接用它放下时的真实底座（含半格偏移），区块卸载时回退到方块顶面
        if (comp.getShriekerId() != null) {
            Entity entity = level.getEntity(comp.getShriekerId());
            if (entity != null) {
                return new Vec3(entity.getX(), entity.getY(), entity.getZ());
            }
        }
        return new Vec3(pos.getX() + 0.5D, supportTop(level, pos), pos.getZ() + 0.5D);
    }

    /**
     * 放置面高度：从脚下所在方块向下找第一个有碰撞的方块，取方块中心处的顶面。
     * 半砖/台阶/耕地/雪层 = 顶面而非方块底面；全方块/空气回退与原行为一致。
     */
    private static double supportTop(ServerLevel level, BlockPos pos) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = 0; dy >= -3; dy--) {
            cursor.set(pos.getX(), pos.getY() + dy, pos.getZ());
            BlockState state = level.getBlockState(cursor);
            if (state.isAir()) continue;
            VoxelShape shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) continue;
            return cursor.getY() + topAt(shape, 0.5D, 0.5D);
        }
        return pos.getY();
    }

    /** 方块中心 (0.5,0.5) 处的碰撞顶面高度（方块局部坐标，0..1）。 */
    private static double topAt(VoxelShape shape, double localX, double localZ) {
        double top = 0.0D;
        boolean hit = false;
        for (AABB box : shape.toAabbs()) {
            if (localX >= box.minX && localX <= box.maxX
                    && localZ >= box.minZ && localZ <= box.maxZ) {
                top = Math.max(top, box.maxY);
                hit = true;
            }
        }
        return hit ? top : shape.max(Direction.Axis.Y);
    }

    /** 每 20t：尖啸体充能（排除监守者本人声音，范围随耳朵升级；收益与本体同一口径）。 */
    public static void accrueAnger(ServerPlayer warden, WardenPlayerComponent comp) {
        if (comp == null || !comp.hasShrieker()) return;
        ServerLevel level = warden.serverLevel();
        Vec3 center = center(level, comp);
        if (center == null) return;

        int small = WardenSoundLedger.countSources(
                level, center, comp.smallRadius(), WardenConstants.SOUND_MEMORY_TICKS, warden.getUUID());
        int large = WardenSoundLedger.countSources(
                level, center, comp.largeRadius(), WardenConstants.SOUND_MEMORY_TICKS, warden.getUUID());
        double gain = WardenConstants.angerGain(small, large);
        if (gain > 0.0D) comp.addShriekerAnger(gain);
    }
}
