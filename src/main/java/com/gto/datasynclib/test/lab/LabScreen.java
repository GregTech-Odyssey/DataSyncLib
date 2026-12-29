package com.gto.datasynclib.test.lab;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import java.util.Arrays;

public final class LabScreen extends AbstractContainerScreen<LabMenu> {
    private static final int TEXT = 0xFFEAF1FA, DIM = 0xFFADC1D4, OK = 0xFF72E4BB, WARN = 0xFFFFB274;
    private static final int GRID_X = 10, GRID_Y = 30, STEP = 18;
    private int layout;
    private Button toggle;

    public LabScreen(LabMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 284;
        imageHeight = 208;
    }

    @Override
    protected void init() {
        super.init();
        buildControls();
    }

    private void buildControls() {
        clearWidgets();
        layout = menu.mode;
        toggle = null;
        if (layout < 0) return;
        if (layout == 1) {
            toggle = button(10, 86, 2, toggleText());
            button(100, 80, 3, "清空数组");
            button(184, 90, 4, "标记刷新");
        } else if (layout == 2) {
            button(10, 86, 1, "保存值 +1");
            button(100, 80, 3, "重置");
            button(184, 90, 4, "手动刷新");
        } else {
            button(10, 62, 1, "数值 +1");
            toggle = button(76, 72, 2, toggleText());
            button(152, 50, 3, "重置");
            button(206, 68, 4, "标记刷新");
        }
    }

    private Button button(int x, int width, int action, String label) {
        Button button = Button.builder(Component.literal(label), b -> menu.submit(action, 0))
                .bounds(leftPos + x, topPos + 179, width, 20).build();
        button.active = !minecraft.player.isSpectator();
        return addRenderableWidget(button);
    }

    private String toggleText() {
        return menu.running ? "暂停自动" : "启动自动";
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (layout != menu.mode) buildControls();
        if (toggle != null) toggle.setMessage(Component.literal(toggleText()));
        menu.flushRequest();
    }

    private int cellAt(double x, double y) {
        double dx = x - leftPos - GRID_X, dy = y - topPos - GRID_Y;
        if (dx < 0 || dy < 0 || dx >= STEP * 8 || dy >= STEP * 8) return -1;
        return (int) dy / STEP * 8 + (int) dx / STEP;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        int index = cellAt(x, y);
        if (menu.mode == 1 && index >= 0 && button == 0 && !minecraft.player.isSpectator()) {
            menu.submit(1, index);
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderBackground(g);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partial, int mouseX, int mouseY) {
        g.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFF111E2C);
        g.fill(leftPos, topPos, leftPos + imageWidth, topPos + 23, 0xFF233B52);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        String name = switch (menu.mode) {
            case 0 -> "计数器";
            case 1 -> "数组";
            case 2 -> "存档";
            default -> "等待服务端同步…";
        };
        text(g, "同步实验室  /  " + name, 10, 7, TEXT);
        if (menu.mode < 0) return;
        String ack = "已确认 #" + menu.accepted;
        text(g, ack, 274 - font.width(ack), 7, DIM);
        LabBlockEntity local = menu.localEntity();
        boolean same = local != null && local.mode() == menu.mode && local.running() == menu.running
                && local.value() == menu.value && (menu.mode != 1 || Arrays.equals(local.cells(), menu.cells));
        String status = local == null ? "本地未加载" : same ? "数据一致" : "数据有差异";
        if (menu.mode == 1) {
            grid(g, local, cellAt(mouseX, mouseY));
            text(g, status, 164, 156, same ? OK : WARN);
        } else {
            if (menu.mode == 0) {
                card(g, 10, "服务端菜单", menu.value, menu.running);
                card(g, 144, "本地方块实体", local == null ? null : local.value(), local != null && local.running());
                text(g, "开启自动运行，观察两侧数值变化。", 12, 128, DIM);
            } else {
                text(g, "当前记录", 12, 36, DIM);
                text(g, "服务端菜单", 12, 58, TEXT);
                text(g, menu.value + "  /  " + state(menu.running), 114, 58, OK);
                text(g, "本地方块实体", 12, 78, TEXT);
                text(g, local == null ? "—" : local.value() + "  /  " + state(local.running()), 114, 78, TEXT);
                g.fill(10, 99, 274, 100, 0xFF385369);
                text(g, "修改保存值后，点击手动刷新同步到本地。", 12, 111, DIM);
                text(g, "拆下再放置，物品只保留数值，不保留运行状态。", 12, 128, DIM);
                if (local != null && !same) status = "本地待刷新";
            }
            text(g, status, 12, 155, same ? OK : WARN);
        }
    }

    private void card(GuiGraphics g, int x, String label, Integer value, boolean running) {
        g.fill(x, 34, x + 130, 114, 0xFF203449);
        text(g, label, x + 10, 44, DIM);
        text(g, value == null ? "—" : value.toString(), x + 10, 67, TEXT);
        if (value != null) text(g, state(running), x + 10, 94, running ? OK : DIM);
    }

    private void grid(GuiGraphics g, LabBlockEntity local, int hovered) {
        int[] localCells = local == null ? null : local.cells();
        for (int i = 0; i < 64; i++) {
            int x = GRID_X + i % 8 * STEP, y = GRID_Y + i / 8 * STEP;
            int value = menu.cells[i];
            boolean diff = localCells != null && value != localCells[i];
            g.fill(x, y, x + 17, y + 17, i == hovered ? 0xFF376688 : diff ? 0xFF703C28 : 0xFF203449);
            String label = Integer.toString(value);
            g.drawCenteredString(font, font.width(label) > 16 ? "…" : label, x + 8, y + 5, diff ? WARN : TEXT);
        }
        int index = Math.max(hovered, 0);
        text(g, "点击格子 +1", 164, 32, TEXT);
        text(g, "橙色表示差异", 164, 47, WARN);
        text(g, "下标  " + index, 164, 67, DIM);
        text(g, "菜单  " + menu.cells[index], 164, 82, OK);
        text(g, "本地  " + (localCells == null ? "—" : localCells[index]), 164, 97, TEXT);
        text(g, "菜单  " + state(menu.running), 164, 117, DIM);
        text(g, "本地  " + (local == null ? "—" : state(local.running())), 164, 132, DIM);
    }

    private String state(boolean running) {
        return running ? "运行中" : "已暂停";
    }

    private void text(GuiGraphics g, String label, int x, int y, int color) {
        g.drawString(font, label, x, y, color, false);
    }
}
