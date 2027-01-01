package com.example.botmod;

import com.google.gson.Gson;
import com.mojang.authlib.GameProfile;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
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
            if (server.getTickCount() % 200 == 0) remember(server); // lưu mỗi 10 giây
            for (BotPlayer bot : new ArrayList<>(BOTS.values())) {
                if (bot.isDeadOrDying()) {
                    tell(bot, "đã chết tại " + bot.blockPosition().toShortString());
                    remove(bot);
                } else bot.brain.tick();
            }
        });
        PayloadTypeRegistry.serverboundPlay().register(Net.Cmd.TYPE, Net.Cmd.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Net.State.TYPE, Net.State.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Net.Items.TYPE, Net.Items.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Net.Cmd.TYPE, (payload, context) -> {
            ServerPlayer me = context.player();
            String line = payload.line().trim();
            if (line.startsWith("kho")) {
                stockAction(me, line.split(" "));
            } else if (line.startsWith("view ")) {
                sendItems(me, line);
            } else if (!line.equals("state")) {
                try {
                    handle(me, ("!bot " + line).split("\\s+"));
                } catch (NumberFormatException e) {
                    reply(me, "Số không hợp lệ");
                }
            }
            sendState(me);
        });
        // Bấm chuột trái hoặc phải vào bot: mở túi đồ
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> openBag(player, entity));
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                hand == InteractionHand.MAIN_HAND ? openBag(player, entity) : InteractionResult.PASS);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> Storage.clear());
        // Người chơi thật vào game: gọi lại các bot đã nhớ
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!(handler.getPlayer() instanceof BotPlayer) && !loaded) {
                server.execute(() -> { if (!loaded) restore(server); });
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            remember(server);
            loaded = false;
            new ArrayList<>(BOTS.values()).forEach(BotMod::remove);
        });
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

    private static InteractionResult openBag(Player player, Entity entity) {
        if (!(entity instanceof BotPlayer bot) || !(player instanceof ServerPlayer me) || me.isSpectator()) {
            return InteractionResult.PASS;
        }
        me.openMenu(new SimpleMenuProvider(
                (id, inv, p) -> new ChestMenu(MenuType.GENERIC_9x4, id, inv, bot.getInventory(), 4),
                Component.literal("Túi đồ của " + bot.getGameProfile().name())));
        return InteractionResult.SUCCESS;
    }

    /** Công cụ, giáp, đồ ăn, khối, rồi tới vật liệu khác. */
    private static int category(ItemStack s) {
        if (s.has(DataComponents.EQUIPPABLE) && s.isDamageableItem()) return 1;
        if (s.isDamageableItem()) return 0;
        if (s.has(DataComponents.FOOD)) return 2;
        return s.getItem() instanceof BlockItem ? 3 : 4;
    }

    private static final Map<UUID, Net.Page> PAGES = new HashMap<>();

    /** kholay <id> <số|stack>, khohut tui|tay, khotudong */
    private static void stockAction(ServerPlayer me, String[] a) {
        if (!Storage.ready) { reply(me, "Kho chưa sẵn sàng"); return; }
        if (a[0].equals("kholay") && a.length == 3) {
            long id = Long.parseLong(a[1]);
            int amount = 0;
            if (a[2].equals("stack")) {
                for (Storage.Entry e : Storage.ALL) if (e.id == id) amount = e.item.getMaxStackSize();
            } else if (a[2].matches("\\d{1,5}")) amount = Integer.parseInt(a[2]);
            reply(me, "Đã lấy " + Storage.take(id, amount, me.getInventory()));
        } else if (a[0].equals("khohut") && a.length == 2) {
            var items = me.getInventory().getNonEquipmentItems();
            int total = 0;
            if (a[1].equals("tay")) {
                ItemStack hand = me.getMainHandItem();
                total = hand.getCount();
                Storage.add(hand);
            } else {
                for (int i = 9; i < items.size(); i++) { // chừa thanh công cụ (ô 0-8)
                    total += items.get(i).getCount();
                    Storage.add(items.get(i));
                }
            }
            reply(me, "Đã đưa vào kho " + total);
        } else if (a[0].equals("khoexp") && a.length == 3 && (a[2].equals("het") || a[2].matches("\\d{1,4}"))) {
            int have = Storage.points(me);
            boolean all = a[2].equals("het");
            if (a[1].equals("gui")) {
                int keepLevel = all ? 0 : Math.max(0, me.experienceLevel - Integer.parseInt(a[2]));
                int keep = all ? 0 : Math.min(have, Storage.pointsFor(keepLevel));
                Storage.xp += have - keep;
                me.setExperienceLevels(all ? 0 : keepLevel);
                me.setExperiencePoints(0);
                reply(me, "Đã gửi " + (have - keep) + " EXP vào kho chung");
            } else {
                long need = all ? Storage.xp
                        : Math.max(0, Storage.pointsFor(me.experienceLevel + Integer.parseInt(a[2])) - have);
                int give = (int) Math.min(Math.min(need, Storage.xp), 1_000_000_000L);
                Storage.xp -= give;
                me.giveExperiencePoints(give);
                reply(me, "Đã lấy " + give + " EXP từ kho chung");
            }
        } else if (a[0].equals("khotudong")) {
            if (!Storage.NO_PICKUP.remove(me.getStringUUID())) Storage.NO_PICKUP.add(me.getStringUUID());
        }
        remember(me.level().getServer());
    }

    /** Gửi vật phẩm (chỉ để xem): "view bot <tên>" hoặc "view kho <tên> <số>". */
    private static void sendItems(ServerPlayer me, String line) {
        String[] a = line.split(" ");
        List<ItemStack> stacks = new ArrayList<>();
        if (a.length == 3 && a[1].equals("bot") && BOTS.containsKey(a[2])) {
            for (ItemStack st : BOTS.get(a[2]).getInventory().getNonEquipmentItems()) stacks.add(st.copy());
        } else if (a.length >= 3 && a[1].equals("kho")) {
            int sort = a.length > 3 ? Integer.parseInt(a[3]) : 0;
            String query = String.join(" ", Arrays.asList(a).subList(Math.min(4, a.length), a.length)).toLowerCase(Locale.ROOT);
            List<Storage.Entry> found = Storage.ALL.stream().filter(e -> query.isEmpty()
                    || e.item.getHoverName().getString().toLowerCase(Locale.ROOT).contains(query)
                    || BuiltInRegistries.ITEM.getKey(e.item.getItem()).getPath().contains(query.replace(' ', '_')))
                    .toList();
            Map<String, List<Storage.Entry>> groups = new LinkedHashMap<>();
            found.forEach(e -> groups.computeIfAbsent(Storage.groupKey(e), k -> new ArrayList<>()).add(e));
            List<List<Storage.Entry>> lines = new ArrayList<>(groups.values());
            Comparator<List<Storage.Entry>> byName = Comparator.comparing(
                    g -> BuiltInRegistries.ITEM.getKey(g.get(0).item.getItem()).getPath());
            Comparator<List<Storage.Entry>> order = switch (sort) {
                case 1 -> Comparator.<List<Storage.Entry>>comparingLong(
                        g -> g.stream().mapToLong(e -> e.count).sum()).reversed().thenComparing(byName);
                case 2 -> byName;
                default -> Comparator.<List<Storage.Entry>>comparingInt(g -> category(g.get(0).item))
                        .thenComparing(byName);
            };
            lines.sort(order);
            int pages = Math.max(1, (lines.size() + 24) / 25);
            int page = Math.max(0, Math.min(pages - 1, Integer.parseInt(a[2])));
            List<Net.Row> rows = new ArrayList<>();
            for (List<Storage.Entry> group : lines.subList(page * 25, Math.min(lines.size(), page * 25 + 25))) {
                Storage.Entry best = group.stream().min(Storage.BEST_FIRST).orElseThrow();
                stacks.add(best.item.copy());
                rows.add(new Net.Row(best.id, group.stream().mapToLong(e -> e.count).sum()));
            }
            PAGES.put(me.getUUID(), new Net.Page(rows, page, pages, true, 0));
        }
        ServerPlayNetworking.send(me, new Net.Items(line, stacks));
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
            reply(me, "!bot tao|xoa|khuvuc|thuthap|dao|khaithac|daohet|cauca|trongcay|giap|tui|den|dung <tên> ... hoặc !bot danhsach");
            return;
        }
        if (cmd.equals("tao")) { create(me, a[2]); return; }
        BotPlayer b = BOTS.get(a[2]);
        if (b == null) { reply(me, "Không có bot tên này"); return; }
        switch (cmd) {
            case "xoa" -> remove(b);
            case "dung" -> { b.brain.stop(); reply(me, "Đã dừng"); }
            case "den" -> {
                b.brain.stop();
                b.teleportTo(me.level(), me.getX(), me.getY(), me.getZ(), Set.of(), me.getYRot(), 0, true);
            }
            case "khuvuc" -> setArea(me, b, a);
            case "thuthap" -> assign(me, b, a, GATHER);
            case "dao" -> assign(me, b, a, ORES);
            case "giap" -> {
                boolean on = a.length > 3 ? a[3].equalsIgnoreCase("bat") : !b.brain.autoArmor;
                if (on) b.brain.autoArmor = true; else b.brain.takeOffArmor();
                reply(me, on ? "Bot sẽ tự mặc giáp trong túi" : "Đã tháo giáp");
            }
            case "daohet" -> {
                if (b.brain.area == null) reply(me, "Hãy đặt khu vực trước");
                else { b.brain.startAll(); b.brain.order = "daohet"; reply(me, "Bắt đầu đào hết khu vực"); }
            }
            case "cauca" -> { b.brain.startFishing(); b.brain.order = "cauca"; reply(me, "Bắt đầu câu cá"); }
            case "trongcay" -> {
                b.brain.replant = a.length > 3 ? a[3].equalsIgnoreCase("bat") : !b.brain.replant;
                reply(me, "Trồng lại cây: " + (b.brain.replant ? "BẬT" : "TẮT"));
            }
            case "khaithac" -> mineBlocks(me, b, a);
            case "tieuphu" -> {
                if (b.brain.area == null) reply(me, "Hãy đặt khu vực rừng trước");
                else { b.brain.startLumber(); b.brain.order = "tieuphu"; reply(me, "Tiều Phu bắt đầu làm việc"); }
            }
            case "nongdan" -> {
                if (b.brain.area == null) reply(me, "Hãy đặt khu vực ruộng trước");
                else { b.brain.startFarm(); b.brain.order = "nongdan"; reply(me, "Nông Dân bắt đầu làm việc"); }
            }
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
            Area area = b.brain.area;
            bots.add(new Net.Info(name, b.brain.job, (int) b.getHealth(), b.getFoodData().getFoodLevel(),
                    b.blockPosition().toShortString(),
                    area == null ? "chưa đặt" : area.min().toShortString() + " -> " + area.max().toShortString(),
                    b.brain.replant, b.getArmorValue(), b.brain.autoArmor, b.experienceLevel));
        });
        Net.Page page = PAGES.getOrDefault(me.getUUID(), new Net.Page(List.of(), 0, 1, true, 0));
        Net.Page stock = new Net.Page(page.rows(), page.page(), page.pages(),
                !Storage.NO_PICKUP.contains(me.getStringUUID()), Storage.xp);
        String json = new Gson().toJson(new Net.Snapshot(LAST.getOrDefault(me.getUUID(), ""), bots, stock));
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
        b.brain.sealed.clear();
        b.brain.area = new Area(me.level(), min, max);
        reply(me, "Khu vực: " + min.toShortString() + " -> " + max.toShortString());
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
        b.brain.order = "khaithac " + String.join(" ", ids);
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
        b.brain.order = a[1] + " " + a[3];
        reply(me, "Bắt đầu: " + a[1] + " " + a[3] + " x" + amount);
    }

    private static void create(ServerPlayer me, String name) {
        MinecraftServer server = me.level().getServer();
        if (!name.matches("[A-Za-z0-9_]{3,16}")) { reply(me, "Tên gồm 3-16 chữ không dấu, số hoặc _"); return; }
        if (server.getPlayerList().getPlayerByName(name) != null) { reply(me, "Tên này đang được dùng"); return; }
        spawn(server, me.level(), name, me.getX(), me.getY(), me.getZ(), me.getYRot());
        reply(me, "Đã tạo bot " + name);
        remember(server);
    }

    private static BotPlayer spawn(MinecraftServer server, ServerLevel level, String name,
                                   double x, double y, double z, float yaw) {
        GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
        BotPlayer bot = new BotPlayer(server, level, profile);
        server.getPlayerList().placeNewPlayer(new FakeConnection(), bot,
                CommonListenerCookie.createInitial(profile, false));
        // nạp lại túi đồ đã lưu
        try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(bot.problemPath(), LOG)) {
            server.getPlayerList().loadPlayerData(bot.nameAndId())
                    .map(data -> TagValueInput.create(problems, bot.registryAccess(), data))
                    .ifPresent(bot::load);
        }
        bot.teleportTo(level, x, y, z, Set.of(), yaw, 0, true);
        bot.setGameMode(GameType.SURVIVAL);
        if (bot.getHealth() <= 0) bot.setHealth(bot.getMaxHealth());
        bot.deathTime = 0;
        BOTS.put(name, bot);
        return bot;
    }

    // ---------- Ghi nhớ ----------

    private static boolean loaded = false; // chỉ ghi file sau khi đã đọc xong

    private static void remember(MinecraftServer server) {
        if (!loaded) return;
        Memory.Saved saved = new Memory.Saved();
        Storage.save(server, saved);
        BOTS.forEach((name, b) -> {
            Memory.SavedBot m = new Memory.SavedBot();
            m.name = name;
            m.dim = Memory.dim(b.level());
            m.x = b.getX(); m.y = b.getY(); m.z = b.getZ(); m.yaw = b.getYRot();
            m.order = b.brain.order;
            m.remaining = b.brain.remaining();
            m.replant = b.brain.replant;
            m.autoArmor = b.brain.autoArmor;
            if (b.brain.fishSpot() != null) m.fishSpot = Memory.pack(b.brain.fishSpot());
            Area area = b.brain.area;
            if (area != null) {
                m.areaDim = Memory.dim(area.level());
                m.areaMin = Memory.pack(area.min());
                m.areaMax = Memory.pack(area.max());
            }
            b.brain.placed.forEach(p -> m.placed.add(Memory.pack(p)));
            b.brain.scaffold.forEach(p -> m.scaffold.add(Memory.pack(p)));
            b.brain.sealed.forEach(p -> m.sealed.add(Memory.pack(p)));
            saved.bots.add(m);
        });
        Memory.write(server, saved);
    }

    private static void restore(MinecraftServer server) {
        Memory.Saved saved = Memory.read(server);
        if (saved == null) return;
        Storage.load(server, saved);
        loaded = true;
        for (Memory.SavedBot m : saved.bots) {
            ServerLevel level = Memory.level(server, m.dim);
            if (level == null || server.getPlayerList().getPlayerByName(m.name) != null) continue;
            BotPlayer b = spawn(server, level, m.name, m.x, m.y, m.z, m.yaw);
            b.brain.replant = m.replant;
            b.brain.autoArmor = m.autoArmor;
            if (m.areaMin != null && Memory.level(server, m.areaDim) != null) {
                b.brain.area = new Area(Memory.level(server, m.areaDim),
                        Memory.unpack(m.areaMin), Memory.unpack(m.areaMax));
            }
            if (m.order != null) resumeOrder(b, m);
            m.placed.forEach(p -> b.brain.placed.add(Memory.unpack(p)));
            m.scaffold.forEach(p -> b.brain.scaffold.add(Memory.unpack(p)));
            m.sealed.forEach(p -> b.brain.sealed.add(Memory.unpack(p)));
        }
    }

    private static void resumeOrder(BotPlayer b, Memory.SavedBot m) {
        String[] o = m.order.split(" ");
        switch (o[0]) {
            case "thuthap" -> b.brain.start(m.order, GATHER.get(o[1]), m.remaining);
            case "dao" -> b.brain.start(m.order, ORES.get(o[1]), m.remaining);
            case "khaithac" -> {
                Set<String> ids = new HashSet<>(Arrays.asList(o).subList(1, o.length));
                b.brain.start(m.order.replace("minecraft:", ""), s -> ids.contains(blockId(s.getBlock())), m.remaining);
            }
            case "daohet" -> b.brain.startAll();
            case "cauca" -> b.brain.startFishing();
            case "tieuphu" -> b.brain.startLumber();
            case "nongdan" -> b.brain.startFarm();
            default -> { return; }
        }
        b.brain.order = m.order;
        b.brain.resume(o[0].equals("daohet") ? 0 : m.remaining,
                m.fishSpot == null ? null : Memory.unpack(m.fishSpot));
    }

    private static void remove(BotPlayer bot) {
        bot.brain.stop();
        BOTS.remove(bot.getGameProfile().name());
        bot.connection.onDisconnect(new DisconnectionDetails(Component.literal("Bot đã rời đi")));
    }
}
