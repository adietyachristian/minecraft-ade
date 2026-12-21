package dev.mcade.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.TerminalInfo;
import dev.mcade.core.TerminalCell;
import dev.mcade.core.TerminalEmulator;
import dev.mcade.core.TerminalSnapshot;
import dev.mcade.core.WorldAnchor;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Pure client-side 3D renderer for pinned live terminal monitors and voxel agent avatars.
 * Uses Minecraft 26.3's {@link SubmitNodeCollector} pipeline — zero server blocks or entities.
 */
public final class AdeWorldRenderer {
    private static final int FULL_BRIGHT = 0x00F000F0;
    private static final int MAX_RENDER_DIST_SQ = 48 * 48;

    private AdeWorldRenderer() {}

    public static void render(LevelRenderContext ctx, HcManager hc, List<WorldAnchor> anchors, String targetedId) {
        if (anchors == null || anchors.isEmpty()) return;
        Vec3 camPos = ctx.levelState().cameraRenderState.pos;
        if (camPos == null) return;

        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        PoseStack pose = ctx.poseStack();
        SubmitNodeCollector collector = ctx.submitNodeCollector();
        long now = System.currentTimeMillis();

        for (WorldAnchor anchor : anchors) {
            if (anchor.distSq(camPos.x, camPos.y, camPos.z) > MAX_RENDER_DIST_SQ) continue;
            boolean targeted = anchor.id().equals(targetedId);
            TerminalInfo info = hc.getTerminal(anchor.terminalAddress());
            AgentState state = info != null ? info.agentState() : AgentState.UNKNOWN;

            pose.pushPose();
            pose.translate(anchor.x() - camPos.x, anchor.y() - camPos.y, anchor.z() - camPos.z);

            if (anchor.kind() == WorldAnchor.Kind.MONITOR) {
                renderMonitor(pose, collector, font, hc, anchor, info, state, targeted, now);
            } else {
                renderNpc(pose, collector, ctx, anchor, info, state, targeted, now);
            }

            pose.popPose();
        }
    }

    private static void renderMonitor(
            PoseStack pose,
            SubmitNodeCollector collector,
            Font font,
            HcManager hc,
            WorldAnchor anchor,
            TerminalInfo info,
            AgentState state,
            boolean targeted,
            long now
    ) {
        // Align local +Z with AnchorRaycast's normal: (-sin(yaw), 0, cos(yaw))
        pose.rotateDegrees(Axis.YP, -anchor.yawDeg());

        float hw = anchor.width() * 0.5f;
        float hh = anchor.height() * 0.5f;
        float framePad = 0.09f;
        float depth = 0.08f;
        int accent = targeted ? McStyle.TEXT_GOLD : McStyle.stateColor(state);

        // Housing box (command-block obsidian + copper/terracotta accent frame)
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) -> {
            // Solid back casing
            drawBox(p, vc, -hw - framePad, -hh - framePad, -depth, hw + framePad, hh + framePad, 0.0f, 0xFF1E1B24);
            // Outer copper/obsidian bezel edges
            float b = 0.035f;
            drawQuadZ(p, vc, -hw - framePad, -hh - framePad, hw + framePad, -hh - framePad + b, 0.004f, accent);
            drawQuadZ(p, vc, -hw - framePad, hh + framePad - b, hw + framePad, hh + framePad, 0.004f, accent);
            drawQuadZ(p, vc, -hw - framePad, -hh - framePad, -hw - framePad + b, hh + framePad, 0.004f, accent);
            drawQuadZ(p, vc, hw + framePad - b, -hh - framePad, hw + framePad, hh + framePad, 0.004f, accent);
            // Dark recessed terminal screen well
            drawQuadZ(p, vc, -hw, -hh, hw, hh, 0.006f, 0xF2100E16);
            // Top header bar on monitor
            float headerH = 0.16f;
            drawQuadZ(p, vc, -hw, hh - headerH, hw, hh, 0.009f, 0xFF23202A);
            drawQuadZ(p, vc, -hw, hh - headerH, -hw + 0.06f, hh, 0.011f, McStyle.stateColor(state));
        });

        // Header text facing +Z (scale negative X so text reads left-to-right from front!)
        float headerH = 0.16f;
        String label = (info != null ? info.shortLabel() : anchor.terminalAddress())
                + "  [" + state.label() + "]"
                + (targeted ? "  <F10>" : "");
        float headerScale = 0.0115f;
        pose.pushPose();
        pose.translate(hw - 0.10f, hh - 0.035f, 0.014f);
        pose.scale(-headerScale, -headerScale, headerScale);
        collector.submitText(
                pose, 0f, 0f,
                Component.literal(label).getVisualOrderText(),
                false, Font.DisplayMode.NORMAL, FULL_BRIGHT,
                targeted ? McStyle.TEXT_GOLD : McStyle.TEXT_WHITE, 0, 0
        );
        pose.popPose();

        // Live VT100/ANSI terminal text surface
        TerminalEmulator emu = hc.getEmulatorFor(anchor.terminalAddress());
        if (emu == null) {
            pose.pushPose();
            pose.translate(hw - 0.12f, hh - headerH - 0.25f, 0.014f);
            pose.scale(-0.010f, -0.010f, 0.010f);
            String msg = hc.isConnected() ? "[mcade] Attaching " + anchor.terminalAddress() + "..." : "[mcade] hc offline";
            collector.submitText(
                    pose, 0f, 0f,
                    Component.literal(msg).getVisualOrderText(),
                    false, Font.DisplayMode.NORMAL, FULL_BRIGHT, McStyle.TEXT_MUTED, 0, 0
            );
            pose.popPose();
            return;
        }

        TerminalSnapshot snap = emu.snapshot();
        float bodyH = anchor.height() - headerH - 0.10f;
        float bodyW = anchor.width() - 0.14f;
        int maxRows = Math.min(snap.rows, 20);
        int maxCols = Math.min(snap.cols, 60);

        // Fit 20 rows into bodyH with crisp monospace scale
        float lineWorldH = bodyH / Math.max(1, maxRows);
        float textScale = Math.min(0.0088f, lineWorldH / (font.lineHeight + 0.5f));
        boolean blinkOn = (now / 530L) % 2 == 0;

        pose.pushPose();
        pose.translate(hw - 0.07f, hh - headerH - 0.05f, 0.015f);
        pose.scale(-textScale, -textScale, textScale);

        float lineStep = lineWorldH / textScale;
        for (int r = 0; r < maxRows; r++) {
            TerminalSnapshot.Row row = snap.lines[r];
            // Group horizontal segments by foreground color (fast & preserves ANSI colors!)
            int c = 0;
            while (c < maxCols) {
                int cp = row.codePoints[c];
                if (cp == ' ' || cp == 0) {
                    c++;
                    continue;
                }
                int fg = (row.flags[c] & TerminalCell.INVERSE) != 0 ? row.bg[c] : row.fg[c];
                int startC = c;
                StringBuilder sb = new StringBuilder();
                while (c < maxCols) {
                    int ncp = row.codePoints[c];
                    int nfg = (row.flags[c] & TerminalCell.INVERSE) != 0 ? row.bg[c] : row.fg[c];
                    if (nfg != fg) break;
                    sb.appendCodePoint(ncp == 0 ? ' ' : ncp);
                    c++;
                }
                // Trim trailing spaces from segment
                int end = sb.length();
                while (end > 0 && sb.charAt(end - 1) == ' ') end--;
                if (end == 0) continue;

                Component comp = McStyle.monoChar(sb.substring(0, end), fg, false, false, false, false);
                float px = startC * 5.45f; // JetBrains Mono approximate cell advance in MC font units
                float py = r * lineStep;
                if (px * textScale <= bodyW) {
                    collector.submitText(
                            pose, px, py,
                            comp.getVisualOrderText(),
                            false, Font.DisplayMode.NORMAL, FULL_BRIGHT,
                            fg | 0xFF000000, 0, 0
                    );
                }
            }
        }

        // Blinking block cursor on 3D screen
        if (snap.cursorVisible && blinkOn && snap.cursorRow >= 0 && snap.cursorRow < maxRows && snap.cursorCol >= 0 && snap.cursorCol < maxCols) {
            float cx = snap.cursorCol * 5.45f;
            float cy = snap.cursorRow * lineStep;
            collector.submitText(
                    pose, cx, cy,
                    Component.literal("█").getVisualOrderText(),
                    false, Font.DisplayMode.NORMAL, FULL_BRIGHT,
                    McStyle.TEXT_DIAMOND, 0, 0
            );
        }

        pose.popPose();
    }

    private static void renderNpc(
            PoseStack pose,
            SubmitNodeCollector collector,
            LevelRenderContext ctx,
            WorldAnchor anchor,
            TerminalInfo info,
            AgentState state,
            boolean targeted,
            long now
    ) {
        double t = now / 1000.0;
        float bob = (float) Math.sin(t * (state == AgentState.WORKING ? 4.5 : 2.0)) * 0.06f;
        float sway = (float) Math.sin(t * (state == AgentState.WORKING ? 6.0 : 1.5)) * (state == AgentState.WORKING ? 14f : 4f);
        int statusCol = McStyle.stateColor(state);
        int outlineCol = targeted ? McStyle.TEXT_GOLD : statusCol;

        // Ground aura / pedestal ring (rotates gently)
        pose.pushPose();
        pose.rotateDegrees(Axis.YP, (float) ((t * 35.0) % 360.0));
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) -> {
            int ringCol = (outlineCol & 0x00FFFFFF) | (targeted ? 0xCC000000 : 0x88000000);
            drawBox(p, vc, -0.42f, 0.01f, -0.42f, 0.42f, 0.045f, -0.34f, ringCol);
            drawBox(p, vc, -0.42f, 0.01f, 0.34f, 0.42f, 0.045f, 0.42f, ringCol);
            drawBox(p, vc, -0.42f, 0.01f, -0.34f, -0.34f, 0.045f, 0.34f, ringCol);
            drawBox(p, vc, 0.34f, 0.01f, -0.34f, 0.42f, 0.045f, 0.34f, ringCol);
        });
        pose.popPose();

        // Body facing player-configured yaw
        pose.pushPose();
        pose.translate(0f, bob, 0f);
        pose.rotateDegrees(Axis.YP, -anchor.yawDeg());

        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) -> {
            int iron = 0xFF3A3646;
            int slate = 0xFF282530;
            int headCol = 0xFF474156;
            int highlight = targeted ? McStyle.TEXT_GOLD : statusCol;

            // Legs
            drawBox(p, vc, -0.20f, 0.08f, -0.10f, -0.04f, 0.56f, 0.10f, iron);
            drawBox(p, vc, 0.04f, 0.08f, -0.10f, 0.20f, 0.56f, 0.10f, iron);

            // Torso (deepslate armor + glowing chest core)
            drawBox(p, vc, -0.26f, 0.56f, -0.14f, 0.26f, 1.18f, 0.14f, slate);
            drawBox(p, vc, -0.10f, 0.78f, 0.13f, 0.10f, 0.98f, 0.165f, statusCol);

            // Head + headphones + glowing visor eyes
            drawBox(p, vc, -0.24f, 1.18f, -0.22f, 0.24f, 1.66f, 0.22f, headCol);
            // Visor bar on +Z face
            drawBox(p, vc, -0.19f, 1.36f, 0.21f, 0.19f, 1.48f, 0.245f, 0xFF100E16);
            drawBox(p, vc, -0.14f, 1.39f, 0.23f, -0.04f, 1.45f, 0.255f, statusCol);
            drawBox(p, vc, 0.04f, 1.39f, 0.23f, 0.14f, 1.45f, 0.255f, statusCol);
            // Coder headphones
            drawBox(p, vc, -0.29f, 1.34f, -0.08f, -0.24f, 1.52f, 0.08f, highlight);
            drawBox(p, vc, 0.24f, 1.34f, -0.08f, 0.29f, 1.52f, 0.08f, highlight);
            // Antenna stem
            drawBox(p, vc, -0.025f, 1.66f, -0.025f, 0.025f, 1.84f, 0.025f, iron);
        });

        // Swaying voxel arms
        pose.pushPose();
        pose.translate(-0.34f, 1.12f, 0f);
        pose.rotateDegrees(Axis.XP, sway);
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) ->
                drawBox(p, vc, -0.08f, -0.48f, -0.09f, 0.08f, 0.0f, 0.09f, 0xFF343040));
        pose.popPose();

        pose.pushPose();
        pose.translate(0.34f, 1.12f, 0f);
        pose.rotateDegrees(Axis.XP, -sway);
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) ->
                drawBox(p, vc, -0.08f, -0.48f, -0.09f, 0.08f, 0.0f, 0.09f, 0xFF343040));
        pose.popPose();

        // Orbiting/spinning floating status cube above antenna
        float cubeBounce = state == AgentState.BLOCKED ? (float) Math.abs(Math.sin(t * 7.0)) * 0.16f : 0f;
        pose.pushPose();
        pose.translate(0f, 1.98f + cubeBounce, 0f);
        pose.rotateDegrees(Axis.YP, (float) ((t * (state == AgentState.WORKING ? 180.0 : 60.0)) % 360.0));
        pose.rotateDegrees(Axis.XP, 35f);
        collector.submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) ->
                drawBox(p, vc, -0.09f, -0.09f, -0.09f, 0.09f, 0.09f, 0.09f, outlineCol));
        pose.popPose();

        pose.popPose();

        // Floating 3D nametag above avatar
        String name = info != null ? info.shortLabel() : anchor.terminalAddress();
        String tag = "[" + state.label() + "] " + name + (targeted ? " <F10>" : "");
        Component comp = Component.literal(tag).withColor(outlineCol & 0x00FFFFFF);
        collector.submitNameTag(
                pose,
                new Vec3(0, 2.38 + bob, 0),
                0,
                comp,
                true,
                FULL_BRIGHT,
                ctx.levelState().cameraRenderState
        );
    }

    private static void drawQuadZ(PoseStack.Pose p, VertexConsumer vc, float x1, float y1, float x2, float y2, float z, int argb) {
        // Double-sided winding so monitors remain crisp from any angle
        vc.addVertex(p, x1, y1, z).setColor(argb);
        vc.addVertex(p, x2, y1, z).setColor(argb);
        vc.addVertex(p, x2, y2, z).setColor(argb);
        vc.addVertex(p, x1, y2, z).setColor(argb);

        vc.addVertex(p, x1, y2, z).setColor(argb);
        vc.addVertex(p, x2, y2, z).setColor(argb);
        vc.addVertex(p, x2, y1, z).setColor(argb);
        vc.addVertex(p, x1, y1, z).setColor(argb);
    }

    private static void drawBox(PoseStack.Pose p, VertexConsumer vc,
                                float x1, float y1, float z1,
                                float x2, float y2, float z2,
                                int argb) {
        int top = shade(argb, 1.15f);
        int side = shade(argb, 0.90f);
        int bot = shade(argb, 0.65f);

        // +Z front
        vc.addVertex(p, x1, y1, z2).setColor(argb);
        vc.addVertex(p, x2, y1, z2).setColor(argb);
        vc.addVertex(p, x2, y2, z2).setColor(argb);
        vc.addVertex(p, x1, y2, z2).setColor(argb);
        // -Z back
        vc.addVertex(p, x2, y1, z1).setColor(side);
        vc.addVertex(p, x1, y1, z1).setColor(side);
        vc.addVertex(p, x1, y2, z1).setColor(side);
        vc.addVertex(p, x2, y2, z1).setColor(side);
        // -X left
        vc.addVertex(p, x1, y1, z1).setColor(side);
        vc.addVertex(p, x1, y1, z2).setColor(side);
        vc.addVertex(p, x1, y2, z2).setColor(side);
        vc.addVertex(p, x1, y2, z1).setColor(side);
        // +X right
        vc.addVertex(p, x2, y1, z2).setColor(side);
        vc.addVertex(p, x2, y1, z1).setColor(side);
        vc.addVertex(p, x2, y2, z1).setColor(side);
        vc.addVertex(p, x2, y2, z2).setColor(side);
        // +Y top
        vc.addVertex(p, x1, y2, z2).setColor(top);
        vc.addVertex(p, x2, y2, z2).setColor(top);
        vc.addVertex(p, x2, y2, z1).setColor(top);
        vc.addVertex(p, x1, y2, z1).setColor(top);
        // -Y bottom
        vc.addVertex(p, x1, y1, z1).setColor(bot);
        vc.addVertex(p, x2, y1, z1).setColor(bot);
        vc.addVertex(p, x2, y1, z2).setColor(bot);
        vc.addVertex(p, x1, y1, z2).setColor(bot);
    }

    private static int shade(int argb, float factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, (int) (((argb >> 16) & 0xFF) * factor));
        int g = Math.min(255, (int) (((argb >> 8) & 0xFF) * factor));
        int b = Math.min(255, (int) ((argb & 0xFF) * factor));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
