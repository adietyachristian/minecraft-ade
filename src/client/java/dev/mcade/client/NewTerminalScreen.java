package dev.mcade.client;

import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.SpaceInfo;
import dev.mcade.core.ShellUtils;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Minecraft modal dialog to spawn a new persistent terminal or coding agent in herdr-core,
 * automatically tagging `herdr.space` and `where` labels so it syncs cleanly with Herdr desktop app.
 */
public final class NewTerminalScreen extends Screen {
    private final Screen parent;
    private final HcManager hc;
    private final String spaceId;
    private final int targetCols;
    private final int targetRows;
    private final String initialCwd;

    private EditBox nameBox;
    private EditBox cwdBox;
    private EditBox cmdBox;
    private String error = "";

    private int boxX, boxY, boxW = 300, boxH = 200;

    public NewTerminalScreen(Screen parent, HcManager hc, String defaultCwd, int targetCols, int targetRows) {
        this(parent, hc, null, defaultCwd, targetCols, targetRows);
    }

    public NewTerminalScreen(Screen parent, HcManager hc, String spaceId, String defaultCwd, int targetCols, int targetRows) {
        super(Component.literal("New Herdr Terminal"));
        this.parent = parent;
        this.hc = hc;
        this.spaceId = spaceId;
        this.targetCols = targetCols;
        this.targetRows = targetRows;
        this.initialCwd = (defaultCwd == null || defaultCwd.isBlank()) ? System.getProperty("user.home", "/") : defaultCwd;
    }

    @Override
    protected void init() {
        boxX = (width - boxW) / 2;
        boxY = (height - boxH) / 2;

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
                .bounds(boxX + 12, boxY + 168, 134, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                .bounds(boxX + 154, boxY + 168, 134, 20).build());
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

        Map<String, String> labels = new HashMap<>();
        SpaceInfo sp = hc.findSpace(spaceId);
        if (sp != null) {
            if (!sp.id().startsWith("mc-")) {
                labels.put("herdr.space", sp.id());
            }
            labels.put("where", sp.displayName() + " / " + (name.isEmpty() ? rawCmd : name));
        } else {
            String folderName = cwd.endsWith("/") && cwd.length() > 1 ? cwd.substring(0, cwd.length() - 1) : cwd;
            int idx = folderName.lastIndexOf('/');
            String base = idx >= 0 ? folderName.substring(idx + 1) : folderName;
            if (!base.isBlank()) {
                labels.put("where", base + " / " + (name.isEmpty() ? rawCmd : name));
            }
        }

        error = "Starting...";
        hc.runTerminal(argv, cwd, name.isEmpty() ? null : name, targetCols, targetRows, labels).whenComplete((info, err) -> {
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

        SpaceInfo sp = hc.findSpace(spaceId);
        String heading = sp != null ? "New Terminal · " + sp.displayName() : "New Herdr Terminal";
        g.centeredText(font, McStyle.clip(font, heading, boxW - 24), boxX + boxW / 2, boxY + 10, McStyle.TEXT_GOLD);
        g.text(font, "Command:", boxX + 12, boxY + 55, McStyle.TEXT_MUTED, false);
        g.text(font, "Working Directory:", boxX + 12, boxY + 91, McStyle.TEXT_MUTED, false);
        g.text(font, "Name (optional):", boxX + 12, boxY + 127, McStyle.TEXT_MUTED, false);

        if (!error.isEmpty()) {
            g.text(font, McStyle.clip(font, error, boxW - 24), boxX + 12, boxY + 157, McStyle.TEXT_REDSTONE, false);
        }

        super.extractRenderState(g, mouseX, mouseY, delta);
    }
}
