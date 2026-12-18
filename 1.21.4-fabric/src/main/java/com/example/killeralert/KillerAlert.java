package com.example.killeralert;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Environment(EnvType.CLIENT)
public class KillerAlert implements ClientModInitializer {

    public static final String MOD_ID = "killeralert";

    private static final Set<UUID> KILLERS = Collections.synchronizedSet(new HashSet<>());
    private static final Set<UUID> DETECTIVES = Collections.synchronizedSet(new HashSet<>());

    private static boolean enabled = true;
    private static KeyBinding toggleKey;

    private static boolean wasDead = false;

    private static final Matrix4f savedProjection = new Matrix4f();

    private static final int TRACER_COLOR = 0xFFAAAAAA;
    private static final int BAR_COLOR = 0xFFAAAAAA;

    private static final int DETECTIVE_COLOR = 0x00FFAA;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.killeralert.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                "category.killeralert"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                notifyToggle(client);
            }

            if (client.player == null) return;

            boolean nowDead = client.player.isDead() || client.player.getHealth() <= 0f;
            if (wasDead && !nowDead) {
                KILLERS.clear();
                DETECTIVES.clear();
            }
            wasDead = nowDead;

            if (!enabled) return;
            if (client.world == null) return;

            for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
                if (player == client.player) continue;

                if (player.getMainHandStack().getItem() == Items.IRON_SWORD) {
                    KILLERS.add(player.getUuid());
                }

                if (player.getMainHandStack().getItem() == Items.BOW) {
                    if (DETECTIVES.add(player.getUuid())) {
                        announceDetective(player.getName().getString());
                    }
                }
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            KILLERS.clear();
            DETECTIVES.clear();
            wasDead = false;
        });

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            String lower = message.getString().toLowerCase();

            boolean newRound =
                    lower.contains("роль:") || lower.contains("role:")
                 || lower.contains("получил нож") || lower.contains("получили нож")
                 || lower.contains("murderer received")
                 || lower.contains("вы - ") || lower.contains("you are")
                 || lower.contains("новая игра") || lower.contains("new game");

            if (newRound) {
                KILLERS.clear();
                DETECTIVES.clear();
            }
        });

        WorldRenderEvents.LAST.register(context -> {
            savedProjection.set(context.projectionMatrix());
        });

        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> {
            if (!enabled) return;
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || client.world == null) return;

            int width = client.getWindow().getScaledWidth();
            int height = client.getWindow().getScaledHeight();

            float tickDelta = tickCounter.getTickDelta(false);

            // ВАЖНО: реальная позиция камеры, а не глаз игрока.
            // В первом лице совпадают, в F5 камера отлетает назад — это чинит проекцию.
            Vec3d camPos = client.gameRenderer.getCamera().getPos();
            Quaternionf camRot = client.gameRenderer.getCamera().getRotation();

            Matrix4f viewMatrix = new Matrix4f();
            viewMatrix.rotate(new Quaternionf(camRot).conjugate());
            viewMatrix.translate((float) -camPos.x, (float) -camPos.y, (float) -camPos.z);

            int cx = width / 2;
            int cy = height / 2;

            List<String> names = new ArrayList<>();

            for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
                if (player == client.player) continue;
                if (!KILLERS.contains(player.getUuid())) continue;

                names.add(player.getName().getString());

                Vec3d lerpPos = player.getLerpedPos(tickDelta);
                Vec3d feet = lerpPos;
                Vec3d head = lerpPos.add(0, player.getHeight(), 0);
                Vec3d center = lerpPos.add(0, player.getHeight() / 2.0, 0);

                float[] centerScr = projectToScreen(center, viewMatrix, width, height);
                float[] headScr = projectToScreen(head, viewMatrix, width, height);
                float[] feetScr = projectToScreen(feet, viewMatrix, width, height);

                if (centerScr == null || headScr == null || feetScr == null) continue;

                int[] centerClamped = clampToEdge(centerScr[0], centerScr[1], cx, cy, width, height);
                drawLine(drawContext, cx, cy, centerClamped[0], centerClamped[1], TRACER_COLOR);

                boolean headVisible = headScr[0] >= 0 && headScr[0] < width
                                   && headScr[1] >= 0 && headScr[1] < height;
                boolean feetVisible = feetScr[0] >= 0 && feetScr[0] < width
                                   && feetScr[1] >= 0 && feetScr[1] < height;

                if (headVisible && feetVisible) {
                    int topY = (int) headScr[1];
                    int botY = (int) feetScr[1];
                    if (botY < topY) { int tmp = topY; topY = botY; botY = tmp; }

                    if (botY - topY < 250) {
                        int barX = (int) centerScr[0];
                        drawContext.fill(barX, topY, barX + 1, botY, BAR_COLOR);
                    }
                }
            }

            int y = 10;
            for (String name : names) {
                Text label = Text.literal("убийца - ").formatted(Formatting.YELLOW)
                        .append(Text.literal(name).formatted(Formatting.RED));
                int tw = client.textRenderer.getWidth(label);
                drawContext.drawTextWithShadow(client.textRenderer, label, width - tw - 10, y, 0xFFFFFFFF);
                y += 12;
            }
        });
    }

    private static float[] projectToScreen(Vec3d worldPos, Matrix4f viewMatrix, int width, int height) {
        Vector4f pos = new Vector4f((float) worldPos.x, (float) worldPos.y, (float) worldPos.z, 1.0f);
        pos.mul(viewMatrix);

        if (pos.z() > -0.05f) {
            pos.z = -0.05f;
        }

        pos.mul(savedProjection);

        float w = pos.w();
        if (Math.abs(w) < 0.0001f) w = 0.0001f;

        float ndcX = pos.x() / w;
        float ndcY = pos.y() / w;

        ndcX = Math.max(-2000f, Math.min(2000f, ndcX));
        ndcY = Math.max(-2000f, Math.min(2000f, ndcY));

        return new float[]{
                (ndcX + 1.0f) * 0.5f * width,
                (1.0f - ndcY) * 0.5f * height
        };
    }

    private static int[] clampToEdge(float sx, float sy, int cx, int cy, int width, int height) {
        int margin = 15;

        if (sx >= margin && sx < width - margin && sy >= margin && sy < height - margin) {
            return new int[]{(int) sx, (int) sy};
        }

        float dx = sx - cx;
        float dy = sy - cy;
        if (Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f) {
            return new int[]{cx, cy};
        }

        float t = 1.0f;
        if (dx > 0.01f) t = Math.min(t, (width - margin - cx) / dx);
        if (dx < -0.01f) t = Math.min(t, (margin - cx) / dx);
        if (dy > 0.01f) t = Math.min(t, (height - margin - cy) / dy);
        if (dy < -0.01f) t = Math.min(t, (margin - cy) / dy);

        return new int[]{
                (int) (cx + dx * t),
                (int) (cy + dy * t)
        };
    }

    private static void drawLine(DrawContext ctx, int x1, int y1, int x2, int y2, int color) {
        int dx = Math.abs(x2 - x1);
        int dy = Math.abs(y2 - y1);
        int sx = x1 < x2 ? 1 : -1;
        int sy = y1 < y2 ? 1 : -1;
        int err = dx - dy;

        while (true) {
            ctx.fill(x1, y1, x1 + 1, y1 + 1, color);
            if (x1 == x2 && y1 == y2) break;
            int e2 = 2 * err;
            if (e2 > -dy) { err -= dy; x1 += sx; }
            if (e2 < dx) { err += dx; y1 += sy; }
        }
    }

    private void announceDetective(String nickname) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return;

        Text msg = Text.literal(nickname)
                .styled(s -> s.withColor(TextColor.fromRgb(DETECTIVE_COLOR)))
                .append(Text.literal(" - детектив").formatted(Formatting.GRAY));
        client.player.sendMessage(msg, false);
    }

    private void notifyToggle(MinecraftClient client) {
        if (client.player == null) return;
        Text msg = Text.literal("[KillerAlert] ").formatted(Formatting.AQUA)
                .append(Text.literal("Режим: ").formatted(Formatting.GRAY))
                .append(Text.literal(enabled ? "Вкл" : "Выкл")
                        .formatted(enabled ? Formatting.GREEN : Formatting.RED));
        client.player.sendMessage(msg, false);
    }
}