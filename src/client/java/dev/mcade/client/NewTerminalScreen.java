package dev.mcade.client;

import dev.mcade.core.HcManager;
import dev.mcade.core.ShellUtils;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure Minecraft modal dialog to spawn a new persistent terminal or coding agent in herdr-core.
 */
public final class NewTerminalScreen extends Screen {
    private final Screen parent;
    private final HcManager hc;
    private final int targetCols;
    private final int targetRows;

    private EditBox nameBox;
    private EditBox cwdBox;
    private EditBox cmdBox;
    private String error = "";

    private int boxX, boxY, boxW = 300, boxH = 196;

    public NewTerminalScreen(Screen parent, HcManager hc, String defaultCwd, int targetCols, int targetRows) {
        super(Component.literal("New Herdr Terminal"));
        this.parent = parent;
        this.hc = hc;
        this.targetCols = targetCols;
        this.targetRows = targetRows;
        this.initialCwd = (defaultCwd == null || defaultCwd.isBlank()) ? System.getProperty("user.home", "/") : defaultCwd;
    }

    private final String initialCwd;

    @Override
    protected void init() {
        boxX = (width - boxW) / 2;
        boxY = (height - boxH) / 2;

        // Preset buttons: Shell / Claude / Codex
        int py = boxY + 26;
        int pw = 88;
        addRenderableWidget(Button.builder(Component.literal(ShellUtils.isWindows() ? "PowerShell" : "Shell"), b -> {
            cmdBox.setValue(ShellUtils.defaultShellPreset());
            if (nameBox.getValue().isBlank()) nameBox.setValue("shell");
        }).bounds(boxX + 12, py, pw, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Claude Code"), b -> {
            cmdBox.setValue("claude");
            if (nameBox.getValue().isBlank()) nameBox.setValue("claude");
        }).bounds(boxX + 106, py, pw, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Codex"), b -> {
            cmdBox.setValue("codex");
            if (nameBox.getValue().isBlank()) nameBox.setValue("codex");
        }).bounds(boxX + 200, py, pw, 20).build());

        cmdBox = new EditBox(font, boxX + 12, boxY + 66, boxW - 24, 18, Component.literal("Command"));
        cmdBox.setMaxLength(256);
        cmdBox.setValue("claude");
        addRenderableWidget(cmdBox);

        cwdBox = new EditBox(font, boxX + 12, boxY + 102, boxW - 24, 18, Component.literal("Directory"));
        cwdBox.setMaxLength(512);
        cwdBox.setValue(initialCwd);
        addRenderableWidget(cwdBox);

        nameBox = new EditBox(font, boxX + 12, boxY + 138, boxW - 24, 18, Component.literal("Name"));
        nameBox.setMaxLength(64);
        nameBox.setValue("");
        addRenderableWidget(nameBox);

        addRenderableWidget(Button.builder(Component.literal("Launch"), b -> launch())
                .bounds(boxX + 12, boxY + 166, 134, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(boxX + 154, boxY + 166, 134, 20).build());
    }

    private void launch() {
        String rawCmd = cmdBox.getValue().trim();
        if (rawCmd.isEmpty()) {
            error = "Command cannot be empty";
            return;
        }
        String cwd = cwdBox.getValue().trim();
        String name = nameBox.getValue().trim();
        List<String> argv = ShellUtils.wrapCommand(rawCmd);

        error = "Starting...";
        hc.runTerminal(argv, cwd, name.isEmpty() ? null : name, targetCols, targetRows).whenComplete((info, err) -> {
            minecraft.execute(() -> {
                if (err != null || info == null) {
                    error = "Failed: " + (err != null ? err.getMessage() : "unknown");
                    return;
                }
                if (parent instanceof AdeScreen ade) {
                    ade.selectTerminal(info.address());
                }
                minecraft.gui.setScreen(parent);
            });
        });
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        g.fill(0, 0, width, height, 0xA8000000);
        McStyle.drawRaisedPanel(g, boxX, boxY, boxW, boxH, McStyle.PANEL_BG);

        g.centeredText(font, "New Herdr Terminal", boxX + boxW / 2, boxY + 10, McStyle.TEXT_GOLD);
        g.text(font, "Command:", boxX + 12, boxY + 55, McStyle.TEXT_MUTED, false);
        g.text(font, "Working Directory:", boxX + 12, boxY + 91, McStyle.TEXT_MUTED, false);
        g.text(font, "Name (optional):", boxX + 12, boxY + 127, McStyle.TEXT_MUTED, false);

        if (!error.isEmpty()) {
            g.text(font, McStyle.clip(font, error, boxW - 24), boxX + 12, boxY + 157, McStyle.TEXT_REDSTONE, false);
        }

        super.extractRenderState(g, mouseX, mouseY, delta);
    }
}
