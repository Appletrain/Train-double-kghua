package com.kghua.npcai.data;

import com.google.gson.JsonObject;

/**
 * NPC 管理端「测试设置」条目（2026-10-21）：
 * 在当天 [startMs, endMs) 窗口内，每局以 chance% 的概率强制刷新 roleId 这个角色。
 * 窗口内该角色同时从正常角色池移除，保证一局最多一个。
 */
public record TestRoleEntry(
        String id,
        String roleId,
        int chance,
        long startMs,
        long endMs,
        String createdBy,
        long createdAt
) {
    public boolean isValid() {
        if (id == null || id.isBlank()) return false;
        if (roleId == null || roleId.isBlank()) return false;
        if (chance < 1 || chance > 100) return false;
        return endMs > startMs;
    }

    public boolean isActive(long nowMs) {
        return startMs <= nowMs && nowMs < endMs;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("roleId", roleId);
        o.addProperty("chance", chance);
        o.addProperty("startMs", startMs);
        o.addProperty("endMs", endMs);
        o.addProperty("createdBy", createdBy == null ? "" : createdBy);
        o.addProperty("createdAt", createdAt);
        return o;
    }

    public static TestRoleEntry fromJson(JsonObject o) {
        try {
            return new TestRoleEntry(
                    o.has("id") ? o.get("id").getAsString() : "",
                    o.has("roleId") ? o.get("roleId").getAsString() : "",
                    o.has("chance") ? o.get("chance").getAsInt() : 0,
                    o.has("startMs") ? o.get("startMs").getAsLong() : 0L,
                    o.has("endMs") ? o.get("endMs").getAsLong() : 0L,
                    o.has("createdBy") ? o.get("createdBy").getAsString() : "",
                    o.has("createdAt") ? o.get("createdAt").getAsLong() : 0L
            );
        } catch (RuntimeException e) {
            return null;
        }
    }
}
