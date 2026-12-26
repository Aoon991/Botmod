package com.example.botmod;

import com.google.gson.Gson;
import com.mojang.authlib.GameProfile;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.BlockHitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.Predicate;

public class BotMod implements ModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("botmod");
    private static final Map<String, BotPlayer> BOTS = new LinkedHashMap<>();
    private static final Map<String, Predicate<BlockState>> GATHER = new LinkedHashMap<>();
    private static final Map<String, Predicate<BlockState>> ORES = new LinkedHashMap<>();
    static {
        GATHER.put("go", tag(BlockTags.LOGS));
        GATHER.put("da", tag(BlockTags.BASE_STONE_OVERWORLD));
        GATHER.put("dat", tag(BlockTags.DIRT));
        GATHER.put("cat", tag(BlockTags.SAND));
        ORES.put("than", st -> Brain.isOre(st, "coal"));
        ORES.put("sat", st -> Brain.isOre(st, "iron"));
        ORES.put("dong", st -> Brain.isOre(st, "copper"));
        ORES.put("vang", st -> Brain.isOre(st, "gold"));
        ORES.put("kimcuong", st -> Brain.isOre(st, "diamond"));
        ORES.put("redstone", st -> Brain.isOre(st, "redstone"));
        ORES.put("lapis", st -> Brain.isOre(st, "lapis"));
        ORES.put("ngocluc", st -> Brain.isOre(st, "emerald"));
        ORES.put("tatca", st -> Brain.isOre(st));
    }

    private static Predicate<BlockState> tag(TagKey<Block> t) { return s -> s.is(t); }

    static void tell(BotPlayer bot, String message) {
        bot.level().getServer().getPlayerList().broadcastSystemMessage(
                Component.literal("[" + bot.getGameProfile().name() + "] " + message), false);
    }

    private static final Map<UUID, String> LAST = new HashMap<>(); // thông báo gần nhất cho bảng điều khiển

    private static void reply(ServerPlayer me, String message) {
        LAST.put(me.getUUID(), message);
        me.sendSystemMessage(Component.literal(message));
    }

    @Override
    public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (BotPlayer bot : new ArrayList<>(BOTS.values())) {
                if (bot.isDeadOrDying()) {
                    tell(bot, "đã chết tại " + bot.blockPosition().toShortString());
                    remove(bot);
                } else bot.brain.tick();
            }
        });
        PayloadTypeRegistry.serverboundPlay().register(Net.Cmd.TYPE, Net.Cmd.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Net.State.TYPE, Net.State.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Net.Cmd.TYPE, (payload, context) -> {
            ServerPlayer me = context.player();
            String line = payload.line().trim();
            if (!line.equals("state")) {
                try {
                    handle(me, ("!bot " + line).split("\\s+"));
                } catch (NumberFormatException e) {
                    reply(me, "Số không hợp lệ");
                }
            }
            sendState(me);
        });
        // Bấm chuột trái vào bot: mở túi đồ
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (!(entity instanceof BotPlayer bot) || !(player instanceof ServerPlayer me) || me.isSpectator()) {
                return InteractionResult.PASS;
            }
            me.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> new ChestMenu(MenuType.GENERIC_9x4, id, inv, bot.getInventory(), 4),
                    Component.literal("Túi đồ của " + bot.getGameProfile().name())));
            return InteractionResult.SUCCESS;
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> new ArrayList<>(BOTS.values()).forEach(BotMod::remove));
        // Lệnh gõ trong chat, bắt đầu bằng !bot
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            String[] a = message.signedContent().trim().split("\\s+");
            if (!a[0].equalsIgnoreCase("!bot")) return true;
            sender.level().getServer().execute(() -> {
                try {
                    handle(sender, a);
                } catch (NumberFormatException e) {
                    reply(sender, "Số không hợp lệ");
                }
            });
            return false;
        });
    }

    private static void handle(ServerPlayer me, String[] a) {
        String cmd = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "trogiup";
        if (cmd.equals("danhsach")) {
            if (BOTS.isEmpty()) reply(me, "Chưa có bot nào");
            BOTS.forEach((name, b) -> reply(me, name + ": " + b.brain.job + " | máu " + (int) b.getHealth()
                    + " | vị trí " + b.blockPosition().toShortString()));
            return;
        }
        if (a.length < 3 || cmd.equals("trogiup")) {
            reply(me, "!bot tao|xoa|khuvuc|thuthap|dao|khaithac|daohet|cauca|trongcay|kho|cat|tui|den|dung <tên> ... hoặc !bot danhsach");
            return;
        }
        if (cmd.equals("tao")) { create(me, a[2]); return; }
        if (cmd.equals("kho") && a[2].equalsIgnoreCase("tatca")) {
            BOTS.values().forEach(bot -> setStorage(me, bot, a));
            return;
        }
        BotPlayer b = BOTS.get(a[2]);
        if (b == null) { reply(me, "Không có bot tên này"); return; }
        switch (cmd) {
            case "xoa" -> remove(b);
            case "dung" -> { b.brain.stop(); reply(me, "Đã dừng"); }
            case "cat" -> b.brain.deposit();
            case "den" -> {
                b.brain.stop();
                b.teleportTo(me.level(), me.getX(), me.getY(), me.getZ(), Set.of(), me.getYRot(), 0, true);
            }
            case "khuvuc" -> setArea(me, b, a);
            case "thuthap" -> assign(me, b, a, GATHER);
            case "dao" -> assign(me, b, a, ORES);
            case "kho" -> setStorage(me, b, a);
            case "daohet" -> {
                if (b.brain.area == null) reply(me, "Hãy đặt khu vực trước");
                else { b.brain.startAll(); reply(me, "Bắt đầu đào hết khu vực"); }
            }
            case "cauca" -> { b.brain.startFishing(); reply(me, "Bắt đầu câu cá"); }
            case "trongcay" -> {
                b.brain.replant = a.length > 3 ? a[3].equalsIgnoreCase("bat") : !b.brain.replant;
                reply(me, "Trồng lại cây: " + (b.brain.replant ? "BẬT" : "TẮT"));
            }
            case "khaithac" -> mineBlocks(me, b, a);
            case "tui" -> {
                StringBuilder out = new StringBuilder("Túi đồ:");
                for (ItemStack s : b.getInventory().getNonEquipmentItems()) {
                    if (s.isEmpty()) continue;
                    out.append(' ').append(s.getHoverName().getString()).append(" x").append(s.getCount());
                    if (s.isDamageableItem()) out.append(" (bền ").append(s.getMaxDamage() - s.getDamageValue()).append(')');
                    out.append(';');
                }
                reply(me, out.toString());
            }
            default -> reply(me, "Không hiểu lệnh. Gõ !bot trogiup");
        }
    }

    private static void sendState(ServerPlayer me) {
        List<Net.Info> bots = new ArrayList<>();
        BOTS.forEach((name, b) -> {
            List<String> items = new ArrayList<>();
            for (ItemStack st : b.getInventory().getNonEquipmentItems()) {
                if (st.isEmpty()) continue;
                String line = st.getHoverName().getString() + " x" + st.getCount();
                if (st.isDamageableItem()) line += " (bền " + (st.getMaxDamage() - st.getDamageValue()) + ")";
                items.add(line);
            }
            Area area = b.brain.area;
            bots.add(new Net.Info(name, b.brain.job, (int) b.getHealth(), b.getFoodData().getFoodLevel(),
                    b.blockPosition().toShortString(),
                    area == null ? "chưa đặt" : area.min().toShortString() + " -> " + area.max().toShortString(),
                    b.brain.chests.size(), b.brain.replant, items));
        });
        String json = new Gson().toJson(new Net.Snapshot(LAST.getOrDefault(me.getUUID(), ""), bots));
        ServerPlayNetworking.send(me, new Net.State(json));
    }

    private static BlockPos pos(String[] a, int i) {
        return new BlockPos(Integer.parseInt(a[i]), Integer.parseInt(a[i + 1]), Integer.parseInt(a[i + 2]));
    }

    private static void setArea(ServerPlayer me, BotPlayer b, String[] a) {
        if (a.length != 9) { reply(me, "Dùng: !bot khuvuc <tên> x1 y1 z1 x2 y2 z2"); return; }
        BlockPos p = pos(a, 3), q = pos(a, 6);
        BlockPos min = new BlockPos(Math.min(p.getX(), q.getX()), Math.min(p.getY(), q.getY()), Math.min(p.getZ(), q.getZ()));
        BlockPos max = new BlockPos(Math.max(p.getX(), q.getX()), Math.max(p.getY(), q.getY()), Math.max(p.getZ(), q.getZ()));
        long volume = (long) (max.getX() - min.getX() + 1) * (max.getY() - min.getY() + 1) * (max.getZ() - min.getZ() + 1);
        if (volume <= 0 || volume > 500_000) { reply(me, "Khu vực quá lớn (tối đa 500000 khối)"); return; }
        b.brain.stop();
        b.brain.placed.clear();
        b.brain.area = new Area(me.level(), min, max);
        reply(me, "Khu vực: " + min.toShortString() + " -> " + max.toShortString());
    }

    private static boolean isStorage(ServerPlayer me, BlockPos p) {
        var entity = me.level().getBlockEntity(p);
        return entity instanceof ChestBlockEntity || entity instanceof BarrelBlockEntity;
    }

    /** !bot kho <tên> [x y z [x2 y2 z2]] | xoa. Cộng thêm rương vào kho của bot. */
    private static void setStorage(ServerPlayer me, BotPlayer b, String[] a) {
        if (a.length == 4 && a[3].equalsIgnoreCase("xoa")) {
            b.brain.stop();
            b.brain.chests.clear();
            reply(me, "Đã xóa kho");
            return;
        }
        BlockPos p = a.length >= 6 ? pos(a, 3) : ((BlockHitResult) me.pick(6, 1, false)).getBlockPos();
        BlockPos q = a.length >= 9 ? pos(a, 6) : p;
        long volume = (long) (Math.abs(p.getX() - q.getX()) + 1) * (Math.abs(p.getY() - q.getY()) + 1)
                * (Math.abs(p.getZ() - q.getZ()) + 1);
        if (volume <= 0 || volume > 10_000) { reply(me, "Vùng kho quá lớn (tối đa 10000 khối)"); return; }
        if (b.brain.chestLevel != me.level()) b.brain.chests.clear();
        b.brain.chestLevel = me.level();
        int added = 0;
        for (BlockPos c : BlockPos.betweenClosed(p, q)) {
            if (isStorage(me, c) && !b.brain.chests.contains(c)) {
                b.brain.chests.add(c.immutable());
                added++;
            }
        }
        reply(me, "Thêm " + added + " rương/thùng, kho hiện có " + b.brain.chests.size());
    }

    private static String blockId(Block block) { return BuiltInRegistries.BLOCK.getKey(block).toString(); }

    /** !bot khaithac <tên> <khối...|nhin> [số lượng] */
    private static void mineBlocks(ServerPlayer me, BotPlayer b, String[] a) {
        if (b.brain.area == null) { reply(me, "Hãy đặt khu vực trước: !bot khuvuc"); return; }
        int end = a.length, amount = 64;
        if (end > 4 && a[end - 1].matches("\\d{1,5}")) amount = Math.max(1, Integer.parseInt(a[--end]));
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 3; i < end; i++) {
            String id;
            if (a[i].equalsIgnoreCase("nhin")) {
                BlockPos p = ((BlockHitResult) me.pick(6, 1, false)).getBlockPos();
                if (me.level().getBlockState(p).isAir()) { reply(me, "Hãy nhìn vào một khối"); return; }
                id = blockId(me.level().getBlockState(p).getBlock());
            } else {
                String raw = a[i].toLowerCase(Locale.ROOT);
                id = raw.contains(":") ? raw : "minecraft:" + raw;
            }
            String wantedId = id;
            if (BuiltInRegistries.BLOCK.stream().noneMatch(k -> blockId(k).equals(wantedId))) {
                reply(me, "Không có khối tên " + id);
                return;
            }
            ids.add(id);
            // quặng: lấy luôn bản deepslate
            if (id.startsWith("minecraft:") && id.endsWith("_ore")) {
                String name = id.substring("minecraft:".length()).replace("deepslate_", "");
                ids.add("minecraft:" + name);
                ids.add("minecraft:deepslate_" + name);
            }
        }
        if (ids.isEmpty()) { reply(me, "Dùng: !bot khaithac <tên> <tên khối hoặc nhin> [số lượng]"); return; }
        String job = "khai thác " + String.join(", ", ids).replace("minecraft:", "");
        b.brain.start(job, s -> ids.contains(blockId(s.getBlock())), amount);
        reply(me, "Bắt đầu " + job + " x" + amount);
    }

    private static void assign(ServerPlayer me, BotPlayer b, String[] a, Map<String, Predicate<BlockState>> types) {
        if (a.length < 4 || !types.containsKey(a[3])) {
            reply(me, "Chọn một loại: " + String.join(", ", types.keySet()));
            return;
        }
        if (b.brain.area == null) { reply(me, "Hãy đặt khu vực trước: !bot khuvuc <tên> x1 y1 z1 x2 y2 z2"); return; }
        int amount = a.length > 4 ? Math.max(1, Integer.parseInt(a[4])) : 64;
        b.brain.start(a[1] + " " + a[3], types.get(a[3]), amount);
        reply(me, "Bắt đầu: " + a[1] + " " + a[3] + " x" + amount);
    }

    private static void create(ServerPlayer me, String name) {
        MinecraftServer server = me.level().getServer();
        if (!name.matches("[A-Za-z0-9_]{3,16}")) { reply(me, "Tên gồm 3-16 chữ không dấu, số hoặc _"); return; }
        if (server.getPlayerList().getPlayerByName(name) != null) { reply(me, "Tên này đang được dùng"); return; }
        GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
        BotPlayer bot = new BotPlayer(server, me.level(), profile);
        server.getPlayerList().placeNewPlayer(new FakeConnection(), bot,
                CommonListenerCookie.createInitial(profile, false));
        // nạp lại túi đồ đã lưu
        try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(bot.problemPath(), LOG)) {
            server.getPlayerList().loadPlayerData(bot.nameAndId())
                    .map(data -> TagValueInput.create(problems, bot.registryAccess(), data))
                    .ifPresent(bot::load);
        }
        bot.teleportTo(me.level(), me.getX(), me.getY(), me.getZ(), Set.of(), me.getYRot(), 0, true);
        bot.setGameMode(GameType.SURVIVAL);
        if (bot.getHealth() <= 0) bot.setHealth(bot.getMaxHealth());
        bot.deathTime = 0;
        BOTS.put(name, bot);
        reply(me, "Đã tạo bot " + name);
    }

    private static void remove(BotPlayer bot) {
        bot.brain.stop();
        BOTS.remove(bot.getGameProfile().name());
        bot.connection.onDisconnect(new DisconnectionDetails(Component.literal("Bot đã rời đi")));
    }
}
