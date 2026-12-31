package pl.schem;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class SchemBuilder implements ClientModInitializer {
    private enum Mode { OFF, BUILD, PASTE }

    private final Path dir = FabricLoader.getInstance().getGameDir().resolve("schematics");
    private final List<Loader.Entry> todo = new ArrayList<>();
    private BlockPos origin;
    private Mode mode = Mode.OFF;
    private int wait;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((d, access) -> d.register(literal("schem")
            .then(literal("load").then(argument("plik", StringArgumentType.greedyString())
                .executes(c -> load(StringArgumentType.getString(c, "plik")))))
            .then(literal("list").executes(c -> list()))
            .then(literal("build").executes(c -> start(Mode.BUILD)))
            .then(literal("paste").executes(c -> start(Mode.PASTE)))
            .then(literal("stop").executes(c -> {
                mode = Mode.OFF;
                return say("Zatrzymano");
            }))));
        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.schembuilder.menu",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_HOME, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (key.consumeClick()) if (mc.player != null) mc.setScreen(new Menu(0));
            tick(mc);
        });
    }

    static int say(String m) {
        var p = Minecraft.getInstance().player;
        if (p != null) p.displayClientMessage(Component.literal("[Schem] " + m), false);
        return 1;
    }

    private int list() {
        try (var files = Files.list(dir)) {
            files.forEach(f -> say(f.getFileName().toString()));
        } catch (Exception e) {
            say("Brak folderu schematics");
        }
        return 1;
    }

    private int load(String name) {
        try {
            List<Loader.Entry> blocks = Loader.load(dir.resolve(name));
            mode = Mode.OFF;
            todo.clear();
            todo.addAll(blocks);
            origin = Minecraft.getInstance().player.blockPosition();
            return say("Wczytano " + todo.size() + " blokow, start w " + origin.toShortString());
        } catch (Exception e) {
            return say("Blad: " + e.getMessage());
        }
    }

    private int start(Mode m) {
        if (todo.isEmpty()) return say("Najpierw /schem load <plik>");
        mode = m;
        return say("Start: " + m);
    }

    private void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            mode = Mode.OFF;
            todo.clear();
            return;
        }
        if (mode == Mode.OFF || mc.screen != null) return;
        if (mode == Mode.PASTE) {
            for (int i = 0; i < 10 && !todo.isEmpty(); i++) {
                Loader.Entry e = todo.removeFirst();
                BlockPos p = origin.offset(e.pos());
                mc.player.connection.sendCommand("setblock " + p.getX() + " " + p.getY() + " " + p.getZ()
                        + " " + BlockStateParser.serialize(e.state()));
            }
        } else if (--wait <= 0) {
            var it = todo.iterator();
            while (it.hasNext()) {
                Loader.Entry e = it.next();
                BlockPos p = origin.offset(e.pos());
                if (mc.level.getBlockState(p).is(e.state().getBlock())) {
                    it.remove();
                } else if (place(mc, p, e.state())) {
                    wait = 4;
                    break;
                }
            }
        }
        if (todo.isEmpty()) {
            mode = Mode.OFF;
            mc.player.displayClientMessage(Component.literal("[Schem] Gotowe"), false);
        }
    }

    private boolean place(Minecraft mc, BlockPos p, BlockState state) {
        var player = mc.player;
        Item item = state.getBlock().asItem();
        if (item == Items.AIR
                || player.getEyePosition().distanceTo(Vec3.atCenterOf(p)) > player.blockInteractionRange()
                || !mc.level.getBlockState(p).canBeReplaced()
                || !mc.level.isUnobstructed(state, p, CollisionContext.empty())) return false;
        int slot = -1;
        for (int i = 0; i < 9; i++) if (player.getInventory().getItem(i).is(item)) { slot = i; break; }
        if (slot < 0) return false;
        for (Direction dir : Direction.values()) {
            BlockPos n = p.relative(dir);
            if (mc.level.getBlockState(n).canBeReplaced()) continue;
            player.getInventory().setSelectedSlot(slot);
            float oldYaw = player.getYRot();
            if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                Direction f = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
                Block b = state.getBlock();
                if (!(b instanceof StairBlock || b instanceof DoorBlock || b instanceof BedBlock)) f = f.getOpposite();
                player.setYRot(f.toYRot());
                player.connection.send(new ServerboundMovePlayerPacket.Rot(player.getYRot(), player.getXRot(),
                        player.onGround(), player.horizontalCollision));
            }
            Direction face = dir.getOpposite();
            Vec3 hit = Vec3.atCenterOf(n).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
            mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, n, false));
            player.swing(InteractionHand.MAIN_HAND);
            player.setYRot(oldYaw);
            return true;
        }
        return false;
    }

    private class Menu extends Screen {
        private final int page;

        Menu(int page) {
            super(Component.literal("SchemBuilder"));
            this.page = page;
        }

        @Override
        protected void init() {
            List<String> names = new ArrayList<>();
            try (var files = Files.list(dir)) {
                files.map(f -> f.getFileName().toString())
                        .filter(n -> n.endsWith(".litematic") || n.endsWith(".schem") || n.endsWith(".nbt"))
                        .sorted().forEach(names::add);
            } catch (Exception e) {
                say("Brak folderu schematics");
            }
            int per = Math.max(1, (height - 80) / 22);
            int pages = Math.max(1, (names.size() + per - 1) / per);
            int x = width / 2 - 100;
            for (int i = page * per, y = 20; i < names.size() && i < (page + 1) * per; i++, y += 22) {
                String n = names.get(i);
                button(n, x, y, 200, () -> load(n));
            }
            if (pages > 1) button("Nastepna strona", x, height - 52, 200,
                    () -> minecraft.setScreen(new Menu((page + 1) % pages)));
            button("Buduj", x, height - 28, 64, () -> { start(Mode.BUILD); onClose(); });
            button("Wklej (OP)", x + 68, height - 28, 64, () -> { start(Mode.PASTE); onClose(); });
            button("Stop", x + 136, height - 28, 64, () -> { mode = Mode.OFF; say("Zatrzymano"); onClose(); });
        }

        private void button(String text, int x, int y, int w, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, 20).build());
        }
    }
}
