package com.cowboymod.warden;

public final class WardenShieldSelfTest {
    public static void main(String[] args) {
        // 低于 600 不显示护盾（0 层）
        require(WardenConstants.shieldLayers(0.0D) == 0, "<600 (0) must be 0");
        require(WardenConstants.shieldLayers(599.999D) == 0, "<600 (599.999) must be 0");
        require(WardenConstants.shieldLayers(Double.NaN) == 0, "NaN must be 0");

        // 600~899：第一击扣 450 后跌破 600 → 1 层
        require(WardenConstants.shieldLayers(600.0D) == 1, "600 must be 1 layer");
        require(WardenConstants.shieldLayers(650.0D) == 1, "650 must be 1 layer");
        require(WardenConstants.shieldLayers(899.999D) == 1, "899.999 must be 1 layer");

        // ≥900：先每击 -300，落入 600~899 后再吃最后一层 -450
        require(WardenConstants.shieldLayers(900.0D) == 2, "900 must be 2 layers");
        require(WardenConstants.shieldLayers(1199.999D) == 2, "1199.999 must be 2 layers");
        require(WardenConstants.shieldLayers(1200.0D) == 3, "1200 must be 3 layers");
        require(WardenConstants.shieldLayers(1499.999D) == 3, "1499.999 must be 3 layers");
        require(WardenConstants.shieldLayers(1500.0D) == 4, "1500 must be 4 layers");

        // 与 WardenInvincibilityHandler 扣怒规则逐步模拟交叉验证（0~3000，步长 0.5）
        for (int half = 0; half <= 6000; half++) {
            double anger = half * 0.5D;
            double remaining = anger;
            int simulated = 0;
            while (remaining >= WardenConstants.INVINCIBLE_ANGER) {
                double loss = remaining >= WardenConstants.ANGER_HIT_TIER
                        ? WardenConstants.ANGER_HIT_LOSS_HIGH
                        : WardenConstants.ANGER_HIT_LOSS_MID;
                remaining = Math.max(0.0D, remaining - loss);
                simulated++;
            }
            require(WardenConstants.shieldLayers(anger) == simulated,
                    "shieldLayers mismatch at anger=" + anger + " expected=" + simulated);
        }

        // 600 怒以上持续音效音量 = 原 0.75 的 25%
        require(WardenConstants.MUSIC_VOLUME == 0.1875F, "MUSIC_VOLUME must be 0.1875");
        System.out.println("WardenShieldSelfTest PASS");
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
