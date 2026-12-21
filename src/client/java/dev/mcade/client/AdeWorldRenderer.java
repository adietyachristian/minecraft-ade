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
        float border = Math.max(0.06f, Math.min(0.14f, Math.min(anchor.width(), anchor.height()) * 0.03f));
        float headerH = Math.max(0.16f, Math.min(0.32f, anchor.height() * 0.09f));
        int stateCol = McStyle.stateColor(state);
        int frameCol = targeted ? McStyle.TEXT_GOLD : 0xFF8E5A3C; // Minecraft command-block copper/terracotta frame
        int housingCol = 0xFF342E3F;

        // Layer 0: Solid 3D housing + 4 OUTER frame bars (never overlapping the screen plane!)
        collector.order(0).submitCustomGeometry(pose, RenderTypes.debugQuads(), (p, vc) -> {
            // Back casing well behind the text plane (z: -0.14 .. -0.04)
            drawBox(p, vc, -hw - border, -hh - border, -0.14f, hw + border, hh + border, -0.04f, housingCol);
            // Outer copper/gold frame bars around the screen perimeter
            drawBox(p, vc, -hw - border, hh, -0.04f, hw + border, hh + border, 0.02f, frameCol);          // top
            drawBox(p, vc, -hw - border, -hh - border, -0.04f, hw + border, -hh, 0.02f, frameCol);        // bottom
            drawBox(p, vc, -hw - border, -hh, -0.04f, -hw, hh, 0.02f, frameCol);                          // left
            drawBox(p, vc, hw, -hh, -0.04f, hw + border, hh, 0.02f, frameCol);                            // right
            // Corner rivets (command-block detail!)
            drawBox(p, vc, -hw - border, hh, 0.02f, -hw, hh + border, 0.032f, targeted ? 0xFFFFFFFF : stateCol);
            drawBox(p, vc, hw, hh, 0.02f, hw + border, hh + border, 0.032f, targeted ? 0xFFFFFFFF : stateCol);
            drawBox(p, vc, -hw - border, -hh - border, 0.02f, -hw, -hh, 0.032f, 0xFF5A3622);
            drawBox(p, vc, hw, -hh - border, 0.02f, hw + border, -hh, 0.032f, 0xFF5A3622);
        });

        // Subtle label on back face (facing -Z, CCW toward viewer behind monitor)
        pose.pushPose();
        pose.translate(0.35f, 0.08f, -0.16f);
        pose.rotateDegrees(Axis.YP, 180f);
        pose.scale(0.012f, -0.012f, 0.012f);
        collector.order(2).submitText(
                pose, 0f, 0f,
                Component.literal("MCADE · " + anchor.terminalAddress()).getVisualOrderText(),
                false, Font.DisplayMode.NORMAL, FULL_BRIGHT, 0xFF9C96AD, 0, 0
        );
        pose.popPose();

        // Layer 1: Screen well + header background via submitTextBackground
        // Must use scale(+s, -s, +s) matching vanilla submitNameTag so quads stay CCW (front-facing, never culled!)
        float headerScale = Math.max(0.008f, (headerH * 0.62f) / Math.max(1, font.lineHeight));
        pose.pushPose();
        pose.translate(-hw, hh, 0.02f);
        pose.scale(headerScale, -headerScale, headerScale);
        float sw = anchor.width() / headerScale;
        float sh = anchor.height() / headerScale;
        float hhScaled = headerH / headerScale;

        // Dark obsidian terminal well background
        collector.order(1).submitTextBackground(pose, 0f, hhScaled, sw, sh, 0xF5111019, Font.DisplayMode.NORMAL, FULL_BRIGHT);
        // Header bar background
        collector.order(1).submitTextBackground(pose, 0f, 0f, sw, hhScaled, 0xFF282334, Font.DisplayMode.NORMAL, FULL_BRIGHT);
        // Left status indicator block inside header
        collector.order(2).submitTextBackground(pose, 0f, 0f, 5f, hhScaled, stateCol, Font.DisplayMode.NORMAL, FULL_BRIGHT);

        // Header text (Layer 2 — guaranteed in front of background!)
        String label = (info != null ? info.shortLabel() : anchor.terminalAddress())
                + "  [" + state.label() + "]"
                + (targeted ? "  <F10>" : "");
        collector.order(2).submitText(
                pose, 9f, (hhScaled - font.lineHeight) * 0.5f + 0.5f,
                Component.literal(label).getVisualOrderText(),
                false, Font.DisplayMode.NORMAL, FULL_BRIGHT,
                targeted ? McStyle.TEXT_GOLD : McStyle.TEXT_WHITE, 0, 0
        );
        pose.popPose();

        // Layer 2: Live VT100/ANSI terminal text surface (dynamically scaled to fill the ENTIRE monitor!)
        TerminalEmulator emu = hc.getEmulatorFor(anchor.terminalAddress());
        if (emu == null) {
            pose.pushPose();
            pose.translate(-hw + 0.12f, hh - headerH - 0.25f, 0.03f);
            float msgScale = Math.max(0.011f, anchor.width() * 0.0035f);
            pose.scale(msgScale, -msgScale, msgScale);
            String msg = hc.isConnected() ? "[mcade] Attaching " + anchor.terminalAddress() + "..." : "[mcade] hc offline — start herdr-core";
            collector.order(2).submitText(
                    pose, 0f, 0f,
                    Component.literal(msg).getVisualOrderText(),
                    false, Font.DisplayMode.NORMAL, FULL_BRIGHT, McStyle.TEXT_GOLD, 0, 0
            );
            pose.popPose();
            return;
        }

        TerminalSnapshot snap = emu.snapshot();
        float padX = Math.max(0.06f, anchor.width() * 0.02f);
        float padY = Math.max(0.04f, anchor.height() * 0.02f);
        float bodyW = Math.max(0.5f, anchor.width() - padX * 2f);
        float bodyH = Math.max(0.4f, anchor.height() - headerH - padY * 2f);

        int drawRows = Math.max(1, snap.rows);
        int drawCols = Math.max(1, snap.cols);
        // Measure actual monospace cell advance directly from the bundled JetBrains Mono font
        int cellAdv = Math.max(5, font.width(McStyle.monoChar("M", 0xFFFFFFFF, false, false, false, false)));
        float lineH = Math.max(8f, font.lineHeight + 0.8f);

        // Compute dynamic scale to fill BOTH width and height of the 3D monitor
        float scaleX = bodyW / (drawCols * cellAdv);
        float scaleY = bodyH / (drawRows * lineH);
        float textScale = Math.min(scaleX, scaleY);

        // Center the fitted terminal grid cleanly inside the screen well
        float usedW = drawCols * cellAdv * textScale;
        float usedH = drawRows * lineH * textScale;
        float offsetX = -hw + padX + (bodyW - usedW) * 0.5f;
        float offsetY = hh - headerH - padY - (bodyH - usedH) * 0.5f;
        boolean blinkOn = (now / 530L) % 2 == 0;

        pose.pushPose();
        pose.translate(offsetX, offsetY, 0.03f);
        pose.scale(textScale, -textScale, textScale);

        boolean drewAnyText = false;
        for (int r = 0; r < drawRows; r++) {
            TerminalSnapshot.Row row = snap.lines[r];
            float py = r * lineH;
            int c = 0;
            while (c < drawCols) {
                int cp = row.codePoints[c];
                if (cp == ' ' || cp == 0) {
                    c++;
                    continue;
                }
                int fg = (row.flags[c] & TerminalCell.INVERSE) != 0 ? row.bg[c] : row.fg[c];
                int startC = c;
                StringBuilder sb = new StringBuilder();
                while (c < drawCols) {
                    int ncp = row.codePoints[c];
                    int nfg = (row.flags[c] & TerminalCell.INVERSE) != 0 ? row.bg[c] : row.fg[c];
                    if (nfg != fg) break;
                    sb.appendCodePoint(ncp == 0 ? ' ' : ncp);
                    c++;
                }
                int end = sb.length();
                while (end > 0 && sb.charAt(end - 1) == ' ') end--;
                if (end == 0) continue;

                drewAnyText = true;
                Component comp = McStyle.monoChar(sb.substring(0, end), fg, false, false, false, false);
                float px = startC * cellAdv;
                collector.order(2).submitText(
                        pose, px, py,
                        comp.getVisualOrderText(),
                        false, Font.DisplayMode.NORMAL, FULL_BRIGHT,
                        fg | 0xFF000000, 0, 0
                );
            }
        }

        if (!drewAnyText) {
            collector.order(2).submitText(
                    pose, 2f, 4f,
                    Component.literal("> " + anchor.terminalAddress() + " ready (press F10)").getVisualOrderText(),
                    false, Font.DisplayMode.NORMAL, FULL_BRIGHT, McStyle.TEXT_EMERALD, 0, 0
            );
        }

        if (snap.cursorVisible && blinkOn && snap.cursorRow >= 0 && snap.cursorRow < drawRows && snap.cursorCol >= 0 && snap.cursorCol < drawCols) {
            float cx = snap.cursorCol * cellAdv;
            float cy = snap.cursorRow * lineH;
            collector.order(2).submitText(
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
