package com.kghua.npcai.client.screen;

import com.kghua.npcai.network.SaveTestRolePacket;
import io.wifi.starrailexpress.api.SRERole;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.agmas.noellesroles.Noellesroles;
import org.agmas.noellesroles.utils.RoleUtils;
import org.agmas.harpymodloader.modded_murder.PlayerRoleWeightManager;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * NPC 管理端「测试设置」→ 添加测试角色（2026-10-21 / 3.4.29）。
 *
 * <p>选择角色 + 填写出现概率（1%~100%）+ 当天时间段（HH:mm，最晚 24:00）。
 * 只做客户端表单校验；概率掷骰与服务端时间落库由 TestRoleService 负责。</p>
 */
public class AddTestRoleScreen extends Screen {
    private static final int PANEL_W = 380;
    private static final int PANEL_H = 320;

    private static final int LIST_X_OFF = 10;
    private static final int LIST_Y_OFF = 48;
    private static final int LIST_W = PANEL_W - 20;
    private static final int LIST_H = 144;
    private static final int ROLE_ROW_H = 16;

    private final Screen parentScreen;
    private final List<SRERole> allRoles = new ArrayList<>();
    private final List<SRERole> filteredRoles = new ArrayList<>();

    private EditBox searchBox;
    private EditBox chanceBox;
    private EditBox startBox;
    private EditBox endBox;

    private String searchText = "";
    private SRERole selectedRole = null;
    private int roleScroll = 0;
    private String errorText = "";

    public AddTestRoleScreen(Screen parentScreen) {
        super(Component.literal("添加测试角色"));
        this.parentScreen = parentScreen;
    }

    private void backToParent() {
        if (this.minecraft != null && parentScreen != null) {
            this.minecraft.setScreen(parentScreen);
        } else {
            onClose();
        }
    }

    @Override
    protected void init() {
        super.init();

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        allRoles.clear();
        List<SRERole> sorted = Noellesroles.getAllRolesSorted(true);
        if (sorted != null) allRoles.addAll(sorted);
        refilterRoles();

        this.searchBox = new EditBox(this.font, px + 46, py + 26, 190, 16, Component.literal(""));
        this.searchBox.setMaxLength(32);
        this.searchBox.setHint(Component.literal("搜索角色名 / ID"));
        this.searchBox.setResponder(text -> {
            searchText = text == null ? "" : text;
            roleScroll = 0;
            refilterRoles();
        });
        this.addRenderableWidget(this.searchBox);

        LocalTime now = LocalTime.now();
        String nowText = String.format(Locale.ROOT, "%02d:%02d", now.getHour(), now.getMinute());

        this.chanceBox = new EditBox(this.font, px + 40, py + 210, 48, 16, Component.literal(""));
        this.chanceBox.setMaxLength(3);
        this.chanceBox.setFilter(s -> s.matches("\\d*"));
        this.chanceBox.setValue("100");
        this.addRenderableWidget(this.chanceBox);

        this.startBox = new EditBox(this.font, px + 130, py + 210, 48, 16, Component.literal(""));
        this.startBox.setMaxLength(5);
        this.startBox.setValue(nowText);
        this.addRenderableWidget(this.startBox);

        this.endBox = new EditBox(this.font, px + 220, py + 210, 48, 16, Component.literal(""));
        this.endBox.setMaxLength(5);
        this.endBox.setValue("24:00");
        this.addRenderableWidget(this.endBox);

        this.addRenderableWidget(new NoShadowButton(px + 80, py + 246, 90, 20,
            Component.literal("确认添加"), btn -> submit()));
        this.addRenderableWidget(new NoShadowButton(px + 210, py + 246, 90, 20,
            Component.literal("取消"), btn -> backToParent()));
    }

    private void refilterRoles() {
        filteredRoles.clear();
        String q = searchText.trim().toLowerCase(Locale.ROOT);
        for (SRERole role : allRoles) {
            if (q.isEmpty()) {
                filteredRoles.add(role);
                continue;
            }
            String name = RoleUtils.getRoleName(role).getString().toLowerCase(Locale.ROOT);
            ResourceLocation id = role.identifier();
            String path = id == null ? "" : id.getPath().toLowerCase(Locale.ROOT);
            if (name.contains(q) || path.contains(q)) {
                filteredRoles.add(role);
            }
        }
        int maxScroll = Math.max(0, filteredRoles.size() * ROLE_ROW_H - LIST_H);
        if (roleScroll > maxScroll) roleScroll = maxScroll;
    }

    private void submit() {
        if (selectedRole == null) {
            errorText = "请先从列表中选择一个角色";
            return;
        }
        int chance;
        try {
            chance = Integer.parseInt(chanceBox.getValue().trim());
        } catch (NumberFormatException e) {
            errorText = "出现概率必须填写 1~100 的整数";
            return;
        }
        if (chance < 1 || chance > 100) {
            errorText = "出现概率必须在 1%~100%";
            return;
        }
        Integer startMinute = parseMinute(startBox.getValue().trim());
        Integer endMinute = parseMinute(endBox.getValue().trim());
        if (startMinute == null) {
            errorText = "开始时间格式应为 HH:mm";
            return;
        }
        if (endMinute == null) {
            errorText = "结束时间格式应为 HH:mm（最晚 24:00）";
            return;
        }
        if (endMinute <= startMinute) {
            errorText = "结束时间必须晚于开始时间";
            return;
        }

        LocalTime now = LocalTime.now();
        int nowMinute = now.getHour() * 60 + now.getMinute();
        if (startMinute < nowMinute - 2) {
            errorText = "开始时间不能早于当前时间";
            return;
        }
        if (endMinute <= nowMinute) {
            errorText = "结束时间必须晚于当前时间";
            return;
        }

        ResourceLocation roleId = selectedRole.identifier();
        if (roleId == null) {
            errorText = "该角色没有有效 ID";
            return;
        }
        ClientPlayNetworking.send(new SaveTestRolePacket(roleId.toString(), chance, startMinute, endMinute));
        backToParent();
    }

    /** 解析 HH:mm → 当天分钟数；24:00 记为 1440，其它须为 00:00~23:59。 */
    private Integer parseMinute(String text) {
        if (text == null) return null;
        String t = text.trim();
        if ("24:00".equals(t) || "24：00".equals(t)) return 1440;
        if (!t.matches("\\d{1,2}:\\d{2}")) return null;
        String[] parts = t.split(":");
        int h;
        int m;
        try {
            h = Integer.parseInt(parts[0]);
            m = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (h < 0 || h > 23 || m < 0 || m > 59) return null;
        return h * 60 + m;
    }

    private String roleFactionLabel(SRERole role) {
        int type = PlayerRoleWeightManager.getRoleType(role);
        return switch (type) {
            case 1 -> "平民";
            case 2 -> "中立";
            case 3 -> "杀手中立";
            case 4 -> "杀手";
            case 5 -> "警长";
            default -> "?";
        };
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        this.renderBackground(graphics, mouseX, mouseY, delta);

        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;

        TrainStyleRenderHelper.renderPanel(graphics, px, py, PANEL_W, PANEL_H);
        graphics.drawString(this.font, Component.literal("添加测试角色"), px + 10, py + 10, 0xFFFFFFFF, false);
        graphics.drawString(this.font, Component.literal("搜索"), px + 10, py + 30, 0xFFFFFFFF, false);

        // 角色列表
        int listX = px + LIST_X_OFF;
        int listY = py + LIST_Y_OFF;
        TrainStyleRenderHelper.renderCard(graphics, listX, listY, LIST_W, LIST_H);

        graphics.enableScissor(listX + 1, listY + 1, listX + LIST_W - 1, listY + LIST_H - 1);
        int startIndex = Math.max(0, roleScroll / ROLE_ROW_H);
        for (int i = startIndex; i < filteredRoles.size(); i++) {
            int rowY = listY + i * ROLE_ROW_H - roleScroll;
            if (rowY >= listY + LIST_H) break;
            if (rowY + ROLE_ROW_H < listY) continue;
            SRERole role = filteredRoles.get(i);
            boolean selected = role == selectedRole;
            if (selected) {
                graphics.fill(listX + 2, rowY, listX + LIST_W - 2, rowY + ROLE_ROW_H, 0x8033AAFF);
            }
            boolean hover = mouseX >= listX + 2 && mouseX <= listX + LIST_W - 2
                && mouseY >= rowY && mouseY < rowY + ROLE_ROW_H;
            String label = "[" + roleFactionLabel(role) + "] " + RoleUtils.getRoleName(role).getString();
            // 角色列表画在浅黄卡片上（TrainStyleRenderHelper.CARD_BG），必须用深色
            // （用户 2026-10-21：角色名白色根本看不清 → 改黑）
            graphics.drawString(this.font, Component.literal(label), listX + 6, rowY + 4,
                selected ? 0xFF000000 : (hover ? 0xFF7A4A00 : 0xFF2A2A2A), false);
        }
        graphics.disableScissor();

        if (filteredRoles.isEmpty()) {
            graphics.drawString(this.font, Component.literal("没有匹配的角色"), listX + 6, listY + 6,
                0xFF666666, false);
        }

        // 当前选中
        String selectedText = selectedRole == null
            ? "未选择角色"
            : "已选：" + RoleUtils.getRoleName(selectedRole).getString()
                + "（" + selectedRole.identifier() + "）";
        graphics.drawString(this.font, Component.literal(selectedText), px + 10, py + 196,
            selectedRole == null ? 0xFFFF7777 : 0xFF55FF55, false);

        graphics.drawString(this.font, Component.literal("概率%"), px + 10, py + 214, 0xFFFFFFFF, false);
        graphics.drawString(this.font, Component.literal("开始"), px + 102, py + 214, 0xFFFFFFFF, false);
        graphics.drawString(this.font, Component.literal("结束"), px + 192, py + 214, 0xFFFFFFFF, false);
        graphics.drawString(this.font, Component.literal("HH:mm（最晚 24:00）"), px + 275, py + 214,
            0xFF999999, false);

        if (!errorText.isEmpty()) {
            graphics.drawString(this.font, Component.literal(errorText), px + 10, py + 274,
                0xFFFF5555, false);
        }

        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int px = (this.width - PANEL_W) / 2;
            int py = (this.height - PANEL_H) / 2;
            int listX = px + LIST_X_OFF;
            int listY = py + LIST_Y_OFF;
            if (mouseX >= listX + 2 && mouseX <= listX + LIST_W - 2
                && mouseY >= listY + 1 && mouseY <= listY + LIST_H - 1) {
                int row = (int) ((mouseY - listY + roleScroll) / ROLE_ROW_H);
                if (row >= 0 && row < filteredRoles.size()) {
                    selectedRole = filteredRoles.get(row);
                    errorText = "";
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int px = (this.width - PANEL_W) / 2;
        int py = (this.height - PANEL_H) / 2;
        int listX = px + LIST_X_OFF;
        int listY = py + LIST_Y_OFF;
        if (mouseX >= listX && mouseX <= listX + LIST_W
            && mouseY >= listY && mouseY <= listY + LIST_H) {
            int maxScroll = Math.max(0, filteredRoles.size() * ROLE_ROW_H - LIST_H);
            roleScroll -= (int) (scrollY * 16);
            roleScroll = Math.max(0, Math.min(roleScroll, maxScroll));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
