package dev.mcade.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.mcade.core.AnchorRaycast;
import dev.mcade.core.AnchorStore;
import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.TerminalInfo;
import dev.mcade.core.ShellUtils;
import dev.mcade.core.WorldAnchor;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

public final class McAdeClient implements ClientModInitializer {
    public static final String MOD_ID = "mcade";
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "ade"));

    private static HcManager hc;
    private static AnchorStore anchorStore;
    private static KeyMapping openAdeKey;
    private static KeyMapping toggleHudKey;
    private static KeyMapping interact3dKey;
    private static WorldAnchor targetedAnchor;
    private static int tickCounter = 0;

    @Override
    public void onInitializeClient() {
        hc = new HcManager();
        hc.setNotificationListener(AdeToast::push);
        hc.start();

        Path configFile = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcade-anchors.json");
        anchorStore = new AnchorStore(configFile);
        anchorStore.load();

        openAdeKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.mcade.open_ade",
                InputConstants.KEY_F8,
                CATEGORY
        ));
        toggleHudKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.mcade.toggle_hud",
                InputConstants.KEY_F9,
                CATEGORY
        ));
        interact3dKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.mcade.interact_3d",
                InputConstants.KEY_F10,
                CATEGORY
        ));

        // Handle keybinds + 3D anchor raycasting + live background monitor stream sync
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            tickCounter++;
            update3dTargetAndStreams(client);

            while (openAdeKey.consumeClick()) {
                if (client.gui.screen() instanceof AdeScreen) {
                    client.gui.setScreen(null);
                } else {
                    client.gui.setScreen(new AdeScreen(client.gui.screen(), hc, null));
                }
            }
            while (toggleHudKey.consumeClick()) {
                AdeHud.toggle();
            }
            while (interact3dKey.consumeClick()) {
                if (client.gui.screen() == null && targetedAnchor != null) {
                    client.gui.setScreen(new AdeScreen(null, hc, targetedAnchor.terminalAddress()));
                }
            }
        });

        // Clean shutdown of hc socket/reader
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> hc.stop());

        // Compact in-game corner HUD + crosshair 3D prompt + advancement toasts
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "hud"),
                (graphics, deltaTracker) -> AdeHud.render(graphics, hc));

        // Pure client-side 3D world renderer (Live Terminal Monitors + Voxel Agent NPCs)
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            String worldKey = currentWorldKey(mc);
            if (worldKey.isEmpty()) return;
            List<WorldAnchor> anchors = anchorStore.listForWorld(worldKey);
            AdeWorldRenderer.render(ctx, hc, anchors, targetedAnchor != null ? targetedAnchor.id() : null);
        });

        // Add [Herdr ADE] button on Title Screen and Pause Menu (zero mixins!)
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof TitleScreen || screen instanceof PauseScreen) {
                Button adeBtn = Button.builder(Component.translatable("mcade.button.open"), b ->
                                client.gui.setScreen(new AdeScreen(screen, hc, null)))
                        .bounds(scaledWidth - 96, 8, 88, 20)
                        .build();
                Screens.getWidgets(screen).add(adeBtn);
            }
        });

        registerCommands();
    }

    private static void update3dTargetAndStreams(Minecraft mc) {
        String worldKey = currentWorldKey(mc);
        if (worldKey.isEmpty() || mc.player == null) {
            targetedAnchor = null;
            AdeHud.setTargetedAnchor(null);
            if (tickCounter % 40 == 0) hc.syncMonitorStreams(Set.of());
            return;
        }

        List<WorldAnchor> anchors = anchorStore.listForWorld(worldKey);
        if (mc.gui.screen() == null && !anchors.isEmpty()) {
            Vec3 eye = mc.player.getEyePosition();
            Vec3 look = mc.player.getViewVector(1.0f);
            AnchorRaycast.Hit hit = AnchorRaycast.pick(anchors, eye.x, eye.y, eye.z, look.x, look.y, look.z, 12.0);
            targetedAnchor = hit != null ? hit.anchor() : null;
        } else {
            targetedAnchor = null;
        }
        AdeHud.setTargetedAnchor(targetedAnchor);

        // Keep background observe streams alive for pinned 3D monitors (~once every 2s)
        if (tickCounter % 40 == 0) {
            hc.syncMonitorStreams(anchorStore.monitorTerminalsForWorld(worldKey));
        }
    }

    private static String currentWorldKey(Minecraft mc) {
        if (mc.level == null) return "";
        String dim = mc.level.dimension().identifier().toString();
        ServerData srv = mc.getCurrentServer();
        if (srv != null && srv.ip != null && !srv.ip.isBlank()) {
            return "mp:" + srv.ip + "|" + dim;
        }
        if (mc.getSingleplayerServer() != null) {
            return "sp:" + mc.getSingleplayerServer().getWorldData().getLevelName() + "|" + dim;
        }
        return "local|" + dim;
    }

    private static WorldAnchor placeAnchor(Minecraft mc, WorldAnchor.Kind kind, String terminalAddress) {
        return placeAnchor(mc, kind, terminalAddress, 3.2f, 2.0f);
    }

    private static WorldAnchor placeAnchor(Minecraft mc, WorldAnchor.Kind kind, String terminalAddress, float monW, float monH) {
        if (mc.player == null || mc.level == null) return null;
        String worldKey = currentWorldKey(mc);
        Vec3 eye = mc.player.getEyePosition();
        Vec3 look = mc.player.getViewVector(1.0f);
        float playerYaw = mc.player.getYRot();

        double x, y, z;
        float facingYaw;

        if (kind == WorldAnchor.Kind.MONITOR) {
            float safeW = Math.max(1.0f, Math.min(12.0f, monW));
            float safeH = Math.max(0.8f, Math.min(8.0f, monH));
            if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                BlockPos bp = bhr.getBlockPos();
                Direction dir = bhr.getDirection();
                if (dir.getAxis().isHorizontal()) {
                    x = bp.getX() + 0.5 + dir.getStepX() * 0.58;
                    y = bp.getY() + 0.9;
                    z = bp.getZ() + 0.5 + dir.getStepZ() * 0.58;
                    facingYaw = dir.toYRot();
                } else {
                    x = bp.getX() + 0.5;
                    y = bp.getY() + (dir == Direction.UP ? 2.1 : -1.1);
                    z = bp.getZ() + 0.5;
                    facingYaw = (playerYaw + 180f) % 360f;
                }
            } else {
                x = eye.x + look.x * 3.2;
                y = eye.y + look.y * 3.2;
                z = eye.z + look.z * 3.2;
                facingYaw = (playerYaw + 180f) % 360f;
            }
            WorldAnchor a = anchorStore.add(kind, terminalAddress, worldKey, x, y, z, facingYaw, safeW, safeH);
            hc.syncMonitorStreams(anchorStore.monitorTerminalsForWorld(worldKey));
            return a;
        } else {
            // NPC stands on top of the targeted block, or 2.5 blocks ahead
            if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                BlockPos placePos = bhr.getBlockPos().relative(bhr.getDirection());
                x = placePos.getX() + 0.5;
                y = placePos.getY();
                z = placePos.getZ() + 0.5;
            } else {
                x = mc.player.getX() + look.x * 2.5;
                y = mc.player.getY();
                z = mc.player.getZ() + look.z * 2.5;
            }
            facingYaw = (playerYaw + 180f) % 360f;
            return anchorStore.add(kind, terminalAddress, worldKey, x, y, z, facingYaw, 0.8f, 2.1f);
        }
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommands.literal("hc")
                    .executes(ctx -> {
                        Minecraft mc = Minecraft.getInstance();
                        mc.execute(() -> mc.gui.setScreen(new AdeScreen(null, hc, null)));
                        return 1;
                    })
                    .then(ClientCommands.literal("open")
                            .executes(ctx -> {
                                Minecraft mc = Minecraft.getInstance();
                                mc.execute(() -> mc.gui.setScreen(new AdeScreen(null, hc, null)));
                                return 1;
                            })
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String t = StringArgumentType.getString(ctx, "terminal");
                                        Minecraft mc = Minecraft.getInstance();
                                        mc.execute(() -> mc.gui.setScreen(new AdeScreen(null, hc, t)));
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("pin")
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String t = StringArgumentType.getString(ctx, "terminal");
                                        Minecraft mc = Minecraft.getInstance();
                                        WorldAnchor a = placeAnchor(mc, WorldAnchor.Kind.MONITOR, t);
                                        if (a == null) {
                                            ctx.getSource().sendFeedback(Component.literal("[hc] Enter a world/server first.").withStyle(ChatFormatting.RED));
                                            return 0;
                                        }
                                        ctx.getSource().sendFeedback(Component.literal(String.format("[hc] Pinned 3D Monitor %s for %s (%.1fx%.1f). Look & press F10!", a.id(), t, a.width(), a.height()))
                                                .withStyle(ChatFormatting.AQUA));
                                        return 1;
                                    })
                                    .then(ClientCommands.argument("width", FloatArgumentType.floatArg(1.0f, 12.0f))
                                            .then(ClientCommands.argument("height", FloatArgumentType.floatArg(0.8f, 8.0f))
                                                    .executes(ctx -> {
                                                        String t = StringArgumentType.getString(ctx, "terminal");
                                                        float w = FloatArgumentType.getFloat(ctx, "width");
                                                        float h = FloatArgumentType.getFloat(ctx, "height");
                                                        Minecraft mc = Minecraft.getInstance();
                                                        WorldAnchor a = placeAnchor(mc, WorldAnchor.Kind.MONITOR, t, w, h);
                                                        if (a == null) {
                                                            ctx.getSource().sendFeedback(Component.literal("[hc] Enter a world/server first.").withStyle(ChatFormatting.RED));
                                                            return 0;
                                                        }
                                                        ctx.getSource().sendFeedback(Component.literal(String.format("[hc] Pinned 3D Monitor %s for %s (%.1fx%.1f). Look & press F10!", a.id(), t, a.width(), a.height()))
                                                                .withStyle(ChatFormatting.AQUA));
                                                        return 1;
                                                    })))))
                    .then(ClientCommands.literal("size")
                            .then(ClientCommands.argument("width", FloatArgumentType.floatArg(1.0f, 12.0f))
                                    .then(ClientCommands.argument("height", FloatArgumentType.floatArg(0.8f, 8.0f))
                                            .executes(ctx -> {
                                                float w = FloatArgumentType.getFloat(ctx, "width");
                                                float h = FloatArgumentType.getFloat(ctx, "height");
                                                Minecraft mc = Minecraft.getInstance();
                                                String worldKey = currentWorldKey(mc);
                                                WorldAnchor target = targetedAnchor != null ? targetedAnchor
                                                        : (mc.player != null ? anchorStore.findNearest(worldKey, mc.player.getX(), mc.player.getY(), mc.player.getZ(), 8.0) : null);
                                                if (target == null) {
                                                    ctx.getSource().sendFeedback(Component.literal("[hc] Look at a 3D monitor (or stand within 8 blocks).").withStyle(ChatFormatting.GRAY));
                                                    return 0;
                                                }
                                                WorldAnchor updated = anchorStore.updateSize(target.id(), w, h);
                                                if (updated == null) return 0;
                                                ctx.getSource().sendFeedback(Component.literal(String.format("[hc] Resized %s (%s) to %.1fx%.1f blocks.", updated.id(), updated.terminalAddress(), updated.width(), updated.height()))
                                                        .withStyle(ChatFormatting.AQUA));
                                                return 1;
                                            }))))
                    .then(ClientCommands.literal("scale")
                            .then(ClientCommands.argument("factor", FloatArgumentType.floatArg(0.25f, 4.0f))
                                    .executes(ctx -> {
                                        float factor = FloatArgumentType.getFloat(ctx, "factor");
                                        Minecraft mc = Minecraft.getInstance();
                                        String worldKey = currentWorldKey(mc);
                                        WorldAnchor target = targetedAnchor != null ? targetedAnchor
                                                : (mc.player != null ? anchorStore.findNearest(worldKey, mc.player.getX(), mc.player.getY(), mc.player.getZ(), 8.0) : null);
                                        if (target == null) {
                                            ctx.getSource().sendFeedback(Component.literal("[hc] Look at a 3D monitor (or stand within 8 blocks).").withStyle(ChatFormatting.GRAY));
                                            return 0;
                                        }
                                        WorldAnchor updated = anchorStore.updateSize(target.id(), target.width() * factor, target.height() * factor);
                                        if (updated == null) return 0;
                                        ctx.getSource().sendFeedback(Component.literal(String.format("[hc] Scaled %s (%s) to %.1fx%.1f blocks.", updated.id(), updated.terminalAddress(), updated.width(), updated.height()))
                                                .withStyle(ChatFormatting.AQUA));
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("npc")
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String t = StringArgumentType.getString(ctx, "terminal");
                                        Minecraft mc = Minecraft.getInstance();
                                        WorldAnchor a = placeAnchor(mc, WorldAnchor.Kind.NPC, t);
                                        if (a == null) {
                                            ctx.getSource().sendFeedback(Component.literal("[hc] Enter a world/server first.").withStyle(ChatFormatting.RED));
                                            return 0;
                                        }
                                        ctx.getSource().sendFeedback(Component.literal(String.format("[hc] Spawned 3D Agent NPC %s for %s at (%.1f, %.1f, %.1f). Look & press F10!", a.id(), t, a.x(), a.y(), a.z()))
                                                .withStyle(ChatFormatting.GREEN));
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("unpin")
                            .executes(ctx -> {
                                Minecraft mc = Minecraft.getInstance();
                                String worldKey = currentWorldKey(mc);
                                if (targetedAnchor != null) {
                                    WorldAnchor removed = targetedAnchor;
                                    anchorStore.removeById(removed.id());
                                    targetedAnchor = null;
                                    hc.syncMonitorStreams(anchorStore.monitorTerminalsForWorld(worldKey));
                                    ctx.getSource().sendFeedback(Component.literal("[hc] Removed " + removed.kind() + " " + removed.id() + " (" + removed.terminalAddress() + ")").withStyle(ChatFormatting.YELLOW));
                                    return 1;
                                }
                                if (mc.player != null) {
                                    WorldAnchor removed = anchorStore.removeNearest(worldKey, mc.player.getX(), mc.player.getY(), mc.player.getZ(), 8.0);
                                    if (removed != null) {
                                        hc.syncMonitorStreams(anchorStore.monitorTerminalsForWorld(worldKey));
                                        ctx.getSource().sendFeedback(Component.literal("[hc] Removed nearest " + removed.kind() + " " + removed.id() + " (" + removed.terminalAddress() + ")").withStyle(ChatFormatting.YELLOW));
                                        return 1;
                                    }
                                }
                                ctx.getSource().sendFeedback(Component.literal("[hc] No 3D anchor targeted or within 8 blocks.").withStyle(ChatFormatting.GRAY));
                                return 0;
                            })
                            .then(ClientCommands.literal("all")
                                    .executes(ctx -> {
                                        Minecraft mc = Minecraft.getInstance();
                                        String worldKey = currentWorldKey(mc);
                                        int n = anchorStore.clearWorld(worldKey);
                                        targetedAnchor = null;
                                        hc.syncMonitorStreams(Set.of());
                                        ctx.getSource().sendFeedback(Component.literal("[hc] Cleared " + n + " 3D anchors in this world.").withStyle(ChatFormatting.YELLOW));
                                        return n;
                                    })))
                    .then(ClientCommands.literal("anchors")
                            .executes(ctx -> {
                                Minecraft mc = Minecraft.getInstance();
                                List<WorldAnchor> list = anchorStore.listForWorld(currentWorldKey(mc));
                                if (list.isEmpty()) {
                                    ctx.getSource().sendFeedback(Component.literal("[hc] No 3D anchors here. Try /hc pin <id> or /hc npc <id>.").withStyle(ChatFormatting.GRAY));
                                    return 0;
                                }
                                ctx.getSource().sendFeedback(Component.literal("=== 3D Anchors (" + list.size() + ") ===").withStyle(ChatFormatting.GOLD));
                                for (WorldAnchor a : list) {
                                    MutableComponent line = Component.literal(String.format("[%s] %s -> %s %.1fx%.1f (%.0f, %.0f, %.0f)", a.id(), a.kind(), a.terminalAddress(), a.width(), a.height(), a.x(), a.y(), a.z()))
                                            .withStyle(a.kind() == WorldAnchor.Kind.NPC ? ChatFormatting.GREEN : ChatFormatting.AQUA)
                                            .withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/hc open " + a.terminalAddress())));
                                    ctx.getSource().sendFeedback(line);
                                }
                                return list.size();
                            }))
                    .then(ClientCommands.literal("space")
                            .then(ClientCommands.literal("new")
                                    .then(ClientCommands.argument("name", StringArgumentType.word())
                                            .executes(ctx -> {
                                                String name = StringArgumentType.getString(ctx, "name");
                                                String cwd = System.getProperty("user.home", "/");
                                                var sp = hc.createSpace(name, cwd);
                                                ctx.getSource().sendFeedback(Component.literal("[hc] Created space '" + sp.displayName() + "' (" + sp.id() + ")").withStyle(ChatFormatting.AQUA));
                                                return 1;
                                            })
                                            .then(ClientCommands.argument("folder", StringArgumentType.greedyString())
                                                    .executes(ctx -> {
                                                        String name = StringArgumentType.getString(ctx, "name");
                                                        String folder = StringArgumentType.getString(ctx, "folder");
                                                        var sp = hc.createSpace(name, folder);
                                                        ctx.getSource().sendFeedback(Component.literal("[hc] Created space '" + sp.displayName() + "' at " + folder).withStyle(ChatFormatting.AQUA));
                                                        return 1;
                                                    })))))
                    .then(ClientCommands.literal("ls")
                            .executes(ctx -> {
                                List<TerminalInfo> list = hc.getTerminals();
                                if (!hc.isConnected()) {
                                    ctx.getSource().sendFeedback(Component.literal("[hc] Offline: " + hc.getLastError()).withStyle(ChatFormatting.RED));
                                    return 0;
                                }
                                if (list.isEmpty()) {
                                    ctx.getSource().sendFeedback(Component.literal("[hc] No live terminals.").withStyle(ChatFormatting.GRAY));
                                    return 1;
                                }
                                ctx.getSource().sendFeedback(Component.literal("=== Herdr Terminals ===").withStyle(ChatFormatting.GOLD));
                                for (TerminalInfo t : list) {
                                    if (!t.isLive()) continue;
                                    ChatFormatting c = switch (t.agentState()) {
                                        case BLOCKED -> ChatFormatting.LIGHT_PURPLE;
                                        case ERROR -> ChatFormatting.RED;
                                        case WORKING -> ChatFormatting.AQUA;
                                        case DONE -> ChatFormatting.GREEN;
                                        default -> ChatFormatting.GRAY;
                                    };
                                    MutableComponent line = Component.literal("[" + t.address() + "] ")
                                            .withStyle(ChatFormatting.YELLOW)
                                            .append(Component.literal(t.agentState().label() + " ").withStyle(c))
                                            .append(Component.literal(t.displayName()).withStyle(ChatFormatting.WHITE))
                                            .withStyle(s -> s.withClickEvent(new ClickEvent.RunCommand("/hc open " + t.address())));
                                    ctx.getSource().sendFeedback(line);
                                }
                                return list.size();
                            }))
                    .then(ClientCommands.literal("hud")
                            .executes(ctx -> {
                                AdeHud.toggle();
                                ctx.getSource().sendFeedback(Component.literal("[hc] HUD " + (AdeHud.isVisible() ? "ON" : "OFF")).withStyle(ChatFormatting.AQUA));
                                return 1;
                            }))
                    .then(ClientCommands.literal("status")
                            .executes(ctx -> {
                                String s = hc.isConnected()
                                        ? "ONLINE v" + hc.getServerVersion() + " (blocked=" + hc.countByState(AgentState.BLOCKED) + ", err=" + hc.countByState(AgentState.ERROR) + ", working=" + hc.countByState(AgentState.WORKING) + ", done=" + hc.countByState(AgentState.DONE) + ")"
                                        : "OFFLINE (" + hc.getLastError() + ")";
                                ctx.getSource().sendFeedback(Component.literal("[hc] " + s).withStyle(hc.isConnected() ? ChatFormatting.GREEN : ChatFormatting.RED));
                                return 1;
                            }))
                    .then(ClientCommands.literal("run")
                            .then(ClientCommands.argument("cmd", StringArgumentType.greedyString())
                                    .executes(ctx -> {
                                        String cmd = StringArgumentType.getString(ctx, "cmd");
                                        hc.runTerminal(ShellUtils.wrapCommand(cmd), System.getProperty("user.home", "/"), null, 100, 30)
                                                .whenComplete((info, err) -> Minecraft.getInstance().execute(() -> {
                                                    if (err != null || info == null) {
                                                        ctx.getSource().sendFeedback(Component.literal("[hc] run failed: " + (err != null ? err.getMessage() : "unknown")).withStyle(ChatFormatting.RED));
                                                    } else {
                                                        ctx.getSource().sendFeedback(Component.literal("[hc] Started " + info.address() + " (click to open)")
                                                                .withStyle(s -> s.withColor(ChatFormatting.GREEN).withClickEvent(new ClickEvent.RunCommand("/hc open " + info.address()))));
                                                    }
                                                }));
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("send")
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .then(ClientCommands.argument("text", StringArgumentType.greedyString())
                                            .executes(ctx -> {
                                                String t = StringArgumentType.getString(ctx, "terminal");
                                                String text = StringArgumentType.getString(ctx, "text");
                                                hc.sendText(t, text).whenComplete((v, err) -> Minecraft.getInstance().execute(() ->
                                                        ctx.getSource().sendFeedback(Component.literal(err == null ? "[hc] Sent to " + t : "[hc] Error: " + err.getMessage())
                                                                .withStyle(err == null ? ChatFormatting.GREEN : ChatFormatting.RED))));
                                                return 1;
                                            }))))
                    .then(ClientCommands.literal("read")
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String t = StringArgumentType.getString(ctx, "terminal");
                                        hc.readLines(t, 12).whenComplete((text, err) -> Minecraft.getInstance().execute(() -> {
                                            if (err != null) {
                                                ctx.getSource().sendFeedback(Component.literal("[hc] Read failed: " + err.getMessage()).withStyle(ChatFormatting.RED));
                                                return;
                                            }
                                            String[] lines = text.split("\n");
                                            int start = Math.max(0, lines.length - 12);
                                            ctx.getSource().sendFeedback(Component.literal("--- " + t + " ---").withStyle(ChatFormatting.GOLD));
                                            for (int i = start; i < lines.length; i++) {
                                                ctx.getSource().sendFeedback(Component.literal(lines[i]).withStyle(ChatFormatting.GRAY));
                                            }
                                        }));
                                        return 1;
                                    })))
                    .then(ClientCommands.literal("kill")
                            .then(ClientCommands.argument("terminal", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String t = StringArgumentType.getString(ctx, "terminal");
                                        hc.kill(t).whenComplete((v, err) -> Minecraft.getInstance().execute(() ->
                                                ctx.getSource().sendFeedback(Component.literal(err == null ? "[hc] Killed " + t : "[hc] Error: " + err.getMessage())
                                                        .withStyle(err == null ? ChatFormatting.YELLOW : ChatFormatting.RED))));
                                        return 1;
                                    })))
            );
        });
    }
}
