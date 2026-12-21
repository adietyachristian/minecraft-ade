package dev.mcade.client;

import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.StatusNotification;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Advancement-style Minecraft toast notifications with real MC sound FX.
 */
public final class AdeToast {
    private static final long SHOW_MS = 4500L;
    private static final int TOAST_W = 196;
    private static final int TOAST_H = 34;

    private record Entry(String title, String subtitle, int color, String icon) {}

    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    private static Entry current;
    private static long currentStartMs;

    private AdeToast() {}

    public static void push(StatusNotification n) {
        boolean blocked = n.current() == AgentState.BLOCKED;
        boolean error = n.current() == AgentState.ERROR;
        String title = blocked ? "Agent Blocked!" : (error ? "Agent Error!" : "Agent Done!");
        String msg = n.terminal().agentMsg();
        String name = n.terminal().shortLabel();
        String subtitle = (msg != null && !msg.isBlank()) ? name + ": " + msg : name + " (" + n.terminal().address() + ")";
        int color = blocked ? McStyle.TEXT_REDSTONE : (error ? 0xFFFF5555 : McStyle.TEXT_EMERALD);
        String icon = blocked ? "!" : (error ? "✖" : "✓");

        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            synchronized (QUEUE) {
                QUEUE.addLast(new Entry(title, subtitle, color, icon));
            }
            if (blocked || error) {
                mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), error ? 0.85f : 1.25f));
            } else {
                mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.0f));
            }
        });
    }

    public static void pushSimple(String title, String subtitle, int color, String icon) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            synchronized (QUEUE) {
                QUEUE.addLast(new Entry(title, subtitle, color, icon));
            }
        });
    }

    public static void render(GuiGraphicsExtractor g, Font font, int screenWidth) {
        render(g, font, screenWidth, 8);
    }

    public static void render(GuiGraphicsExtractor g, Font font, int screenWidth, int topY) {
        long now = System.currentTimeMillis();
        synchronized (QUEUE) {
            if (current == null || now - currentStartMs > SHOW_MS) {
                current = QUEUE.pollFirst();
                currentStartMs = now;
            }
        }
        if (current == null) return;

        long elapsed = now - currentStartMs;
        float slide = 1.0f;
        if (elapsed < 220L) {
            slide = elapsed / 220f;
        } else if (elapsed > SHOW_MS - 260L) {
            slide = Math.max(0f, (SHOW_MS - elapsed) / 260f);
        }
        // Smooth ease-out
        float eased = 1f - (1f - slide) * (1f - slide);
        int x = screenWidth - (int) ((TOAST_W + 8) * eased);
        int y = topY;

        McStyle.drawRaisedPanel(g, x, y, TOAST_W, TOAST_H, 0xF2201D28);
        // Colored accent edge (like Minecraft advancement frame)
        g.fill(x + 2, y + 2, x + 5, y + TOAST_H - 2, current.color);
        // Icon slot
        McStyle.drawRecessedWell(g, x + 9, y + 7, 20, 20, 0xFF14111B);
        g.centeredText(font, current.icon, x + 19, y + 13, current.color);

        g.text(font, current.title, x + 34, y + 7, current.color, true);
        String sub = McStyle.clip(font, current.subtitle, TOAST_W - 42);
        g.text(font, sub, x + 34, y + 19, McStyle.TEXT_WHITE, false);
    }
}
