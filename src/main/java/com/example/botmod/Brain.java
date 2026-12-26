package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.function.Predicate;

/** Bộ não: tìm mục tiêu -> đi tới -> đào -> nhặt đồ -> cất vào thùng. */
public class Brain {
    private final BotPlayer bot;
    public String job = "đang rảnh";
    public ServerLevel chestLevel;
    public Area area;
    public final Set<BlockPos> placed = new HashSet<>(); // khối bot tự đặt, không đào lại
    public final List<BlockPos> chests = new ArrayList<>(); // kho của bot
    private final Deque<BlockPos> toVisit = new ArrayDeque<>();

    private Predicate<BlockState> wanted;
    public boolean replant;                 // bật/tắt trồng lại cây
    private boolean digAll, fishing;
    private BlockPos fishSpot;
    private int fishTicks, fishTry;
    private final Deque<BlockPos> supply = new ArrayDeque<>(); // rương cần ghé để lấy đồ làm cần câu
    private final Map<BlockPos, String> toPlant = new HashMap<>();
    private int remaining;
    private boolean depositing;
    private BlockPos target, digging, lastDug;
    private float progress;
    private int pickupWait;
    private final Deque<Pathfinder.Step> path = new ArrayDeque<>();
    private final Set<BlockPos> unreachable = new HashSet<>();

    public Brain(BotPlayer bot) { this.bot = bot; }

    private static String path(BlockState s) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
    }

    public static boolean isOre(BlockState s) {
        return path(s).endsWith("_ore");
    }

    /** Quặng theo tên, gồm cả bản trong đá sâu. */
    public static boolean isOre(BlockState s, String name) {
        String p = path(s);
        return p.equals(name + "_ore") || p.equals("deepslate_" + name + "_ore");
    }

    public void start(String name, Predicate<BlockState> wanted, int amount) {
        stop();
        this.job = name;
        this.wanted = wanted;
        this.remaining = amount;
    }

    /** Đào mọi khối trong khu vực, từ trên xuống. */
    public void startAll() {
        start("đào hết khu vực", st -> !st.isAir() && st.getFluidState().isEmpty()
                && st.getBlock().defaultDestroyTime() >= 0 && !st.hasBlockEntity(), Integer.MAX_VALUE);
        digAll = true;
    }

    public void startFishing() {
        stop();
        job = "câu cá";
        fishing = true;
        fishSpot = bot.blockPosition();
    }

    public boolean mayClear(BlockState st) { return digAll && wanted != null && wanted.test(st); }

    public void deposit() {
        if (chests.isEmpty()) { BotMod.tell(bot, "chưa có kho. Dùng !bot kho <tên>"); return; }
        depositing = true;
        target = null;
        path.clear();
        toVisit.clear();
        chests.stream().sorted(Comparator.comparingDouble(p -> p.distSqr(bot.blockPosition()))).forEach(toVisit::add);
    }

    private int emptySlots() {
        return (int) bot.getInventory().getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
    }

    public void stop() {
        if (digging != null) bot.level().destroyBlockProgress(bot.getId(), digging, -1);
        wanted = null;
        digAll = fishing = false;
        supply.clear();
        toPlant.clear();
        if (bot.fishing != null) bot.fishing.discard();
        depositing = false;
        target = digging = lastDug = null;
        pickupWait = 0;
        path.clear();
        unreachable.clear();
        job = "đang rảnh";
    }

    private void finish(String message) {
        BotMod.tell(bot, message);
        stop();
    }

    public void tick() {
        bot.setOnGround(true);
        survive();
        if (pickupWait > 0) {
            if (--pickupWait == 0 && lastDug != null) {
                for (ItemEntity item : bot.level().getEntitiesOfClass(ItemEntity.class,
                        new net.minecraft.world.phys.AABB(lastDug).inflate(5))) {
                    item.playerTouch(bot);
                }
            }
            return;
        }
        if (depositing) { tickDeposit(); return; }
        if (fishing) { tickFish(); return; }
        if (bot.tickCount % 20 == 0) plantSaplings();
        if (wanted == null) return;
        if (remaining <= 0) {
            finish("đã làm xong: " + job);
            if (!chests.isEmpty()) deposit();
            return;
        }
        // Túi gần đầy (còn 3 ô trở xuống): đi cất rồi quay lại làm tiếp
        if (emptySlots() <= 3) {
            if (!chests.isEmpty()) { deposit(); return; }
            if (emptySlots() == 0) { finish("túi đầy mà chưa có kho, tôi dừng lại"); return; }
        }
        ServerLevel level = bot.level();
        if (area == null || area.level() != level) { finish("tôi không ở cùng thế giới với khu vực"); return; }
        if (target == null || !wanted.test(level.getBlockState(target))) {
            path.clear();
            target = search(level);
            if (target == null) finish("không tìm thấy gì trong tầm cho việc: " + job);
            return;
        }
        if (Pathfinder.inReach(bot.blockPosition(), target) && path.isEmpty()) {
            if (!Safety.secure(bot, target)) { unreachable.add(target); target = null; return; }
            if (mine(target)) { remaining--; target = null; }
            return;
        }
        if (path.isEmpty() && !plan(level, target)) {
            unreachable.add(target);
            target = null;
            return;
        }
        walk();
    }

    private BlockPos search(ServerLevel level) {
        BlockPos o = bot.blockPosition(), best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(area.min(), area.max())) {
            if (digAll && best != null && p.getY() < best.getY()) continue;
            double d = p.distSqr(o);
            boolean higher = digAll && best != null && p.getY() > best.getY();
            if ((!higher && d >= bestDist) || !level.hasChunkAt(p)) continue;
            if (wanted.test(level.getBlockState(p)) && !unreachable.contains(p) && !placed.contains(p)) {
                best = p.immutable();
                bestDist = d;
            }
        }
        return best;
    }

    private boolean plan(ServerLevel level, BlockPos goal) {
        List<Pathfinder.Step> found = Pathfinder.find(bot, goal);
        if (found == null || found.isEmpty()) return false;
        path.addAll(found);
        return true;
    }

    private void walk() {
        ServerLevel level = bot.level();
        Pathfinder.Step step = path.peek();
        if (step == null) return;
        for (BlockPos cell : step.clear()) {
            if (Pathfinder.passable(level, cell)) continue;
            if (!Pathfinder.diggable(bot, cell) || !Safety.secure(bot, cell)) { path.clear(); return; }
            mine(cell);
            return;
        }
        BlockPos floor = step.pos().below();
        if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty() && !Safety.place(bot, floor)) {
            path.clear();
            return;
        }
        Vec3 from = bot.position(), to = Vec3.atBottomCenterOf(step.pos());
        double dy = to.y - from.y, dx = to.x - from.x, dz = to.z - from.z;
        double flat = Math.sqrt(dx * dx + dz * dz);
        double speed = 0.2;
        Vec3 next;
        if (dy > 0.01) next = from.add(0, Math.min(speed, dy), 0);             // lên trước
        else if (flat > 0.01) {                                                // đi ngang
            double k = Math.min(1, speed / flat);
            next = from.add(dx * k, 0, dz * k);
        } else next = from.add(0, Math.max(-speed, dy), 0);                    // xuống sau
        if (flat > 0.01) {
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            bot.setYRot(yaw);
            bot.setYHeadRot(yaw);
        }
        bot.setDeltaMovement(Vec3.ZERO);
        bot.setPos(next.x, next.y, next.z);
        bot.fallDistance = 0;
        if (next.distanceTo(to) < 0.02) path.poll();
    }

    /** Đào dần theo tốc độ như người chơi. Trả về true khi khối đã vỡ. */
    private boolean mine(BlockPos pos) {
        ServerLevel level = bot.level();
        BlockState state = level.getBlockState(pos);
        if (!Tools.equip(bot, state)) {
            if (digAll) { unreachable.add(pos); target = null; path.clear(); return false; }
            finish("thiếu công cụ và nguyên liệu để đào " + state.getBlock().getName().getString()
                    + " (đưa tôi gỗ, đá cuội hoặc thỏi sắt)");
            return false;
        }
        if (!pos.equals(digging)) { digging = pos; progress = 0; }
        progress += state.getDestroyProgress(bot, level, pos);
        level.destroyBlockProgress(bot.getId(), pos, Math.min(9, (int) (progress * 10)));
        if (progress < 1) return false;
        level.destroyBlockProgress(bot.getId(), pos, -1);
        digging = null;
        String sapling = replant && !digAll && state.is(BlockTags.LOGS)
                && !level.getBlockState(pos.below()).is(BlockTags.LOGS) ? saplingFor(path(state)) : null;
        if (!bot.gameMode.destroyBlock(pos)) { unreachable.add(pos); target = null; path.clear(); return false; }
        if (sapling != null) toPlant.put(pos.immutable(), sapling);
        lastDug = pos;
        pickupWait = 12;
        return true;
    }

    private void tickDeposit() {
        ServerLevel level = bot.level();
        if (level != chestLevel) { finish("kho ở thế giới khác"); return; }
        BlockPos chest = toVisit.peek();
        if (chest == null) { finish("kho đã đầy hoặc không tới được, tôi dừng lại"); return; }
        var container = HopperBlockEntity.getContainerAt(level, chest);
        if (container == null) { toVisit.poll(); path.clear(); return; }
        if (!Pathfinder.inReach(bot.blockPosition(), chest) || !path.isEmpty()) {
            if (path.isEmpty() && !plan(level, chest)) { toVisit.poll(); return; }
            walk();
            return;
        }
        toVisit.poll();
        if (store(container) > 0) return; // còn đồ thừa: sang rương tiếp theo
        depositing = false;
        BotMod.tell(bot, "đã cất đồ vào kho");
        if (wanted == null && !fishing) job = "đang rảnh";
    }

    /** Cất đồ, chỉ giữ công cụ tốt và một ít vật liệu. Trả về số món không cất được. */
    private int store(Container container) {
        boolean rod = false;
        int saplings = 16, blocks = 32, logs = 8, planks = 16, sticks = 8, food = 16, leftover = 0;
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (s.isEmpty() || s.is(Items.CRAFTING_TABLE)) continue;
            if (Tools.healthy(s)) {
                if (s.is(ItemTags.PICKAXES) || s.is(ItemTags.AXES) || s.is(ItemTags.SHOVELS)
                        || s.is(ItemTags.SWORDS)) continue;
                if (s.is(Items.FISHING_ROD) && !rod) { rod = true; continue; }
            }
            int keep = 0;
            if (isSapling(itemPath(s))) { keep = Math.min(saplings, s.getCount()); saplings -= keep; }
            else if (s.has(DataComponents.FOOD)) { keep = Math.min(food, s.getCount()); food -= keep; }
            else if (Safety.isBuilding(s)) { keep = Math.min(blocks, s.getCount()); blocks -= keep; }
            else if (s.is(ItemTags.LOGS)) { keep = Math.min(logs, s.getCount()); logs -= keep; }
            else if (s.is(ItemTags.PLANKS)) { keep = Math.min(planks, s.getCount()); planks -= keep; }
            else if (s.is(Items.STICK)) { keep = Math.min(sticks, s.getCount()); sticks -= keep; }
            int excess = s.getCount() - keep;
            if (excess <= 0) continue;
            int rest = HopperBlockEntity.addItem(null, container, s.copyWithCount(excess), null).getCount();
            s.shrink(excess - rest);
            leftover += rest;
        }
        return leftover;
    }

    private static String itemPath(ItemStack s) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
    }

    private static boolean isSapling(String name) {
        return name.endsWith("_sapling") || name.equals("mangrove_propagule");
    }

    private static String saplingFor(String log) {
        String wood = log.replace("stripped_", "").replace("_log", "").replace("_wood", "");
        return wood.equals("mangrove") ? "mangrove_propagule" : wood + "_sapling";
    }

    /** Trồng mầm vào gốc cây vừa chặt, nếu trong túi có đúng loại. */
    private void plantSaplings() {
        ServerLevel level = bot.level();
        for (var it = toPlant.entrySet().iterator(); it.hasNext(); ) {
            var spot = it.next();
            BlockPos p = spot.getKey();
            if (!replant || area == null || !area.contains(level, p) || !Pathfinder.inReach(bot.blockPosition(), p)
                    || !level.getBlockState(p).canBeReplaced()) continue;
            for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
                if (s.isEmpty() || !itemPath(s).equals(spot.getValue())) continue;
                BlockState sapling = Block.byItem(s.getItem()).defaultBlockState();
                if (sapling.canSurvive(level, p)) {
                    level.setBlockAndUpdate(p, sapling);
                    s.shrink(1);
                    it.remove();
                }
                break;
            }
        }
    }

    // ---------- Câu cá ----------

    private void tickFish() {
        ServerLevel level = bot.level();
        if (!supply.isEmpty()) { fetchSupplies(level); return; }
        if (emptySlots() <= 3) {
            if (chests.isEmpty()) { if (emptySlots() == 0) finish("túi đầy mà chưa có kho"); }
            else { if (bot.fishing != null) bot.fishing.discard(); deposit(); return; }
        }
        if (!Pathfinder.inReach(bot.blockPosition(), fishSpot) || !path.isEmpty()) {
            if (path.isEmpty() && !plan(level, fishSpot)) { finish("không quay lại được chỗ câu"); return; }
            walk();
            return;
        }
        if (!holdRod()) return;
        var hook = bot.fishing;
        if (hook == null) {
            if (++fishTicks < 20) return;
            BlockPos water = findWater(level);
            if (water == null) { finish("không thấy mặt nước đủ gần để câu"); return; }
            lookAt(water);
            useRod();
            fishTicks = 0;
            return;
        }
        fishTicks++;
        if (fishTicks > 60 && !hook.isInWater()) { // quăng trượt: thu lại, thử chỗ khác
            useRod();
            fishTicks = 0;
            if (++fishTry > 10) finish("quăng cần không tới nước, hãy đặt tôi sát mép nước");
            return;
        }
        int bite = nibble(hook);
        if (bite < 0) { finish("bản game này không cho đọc tín hiệu cá cắn"); return; }
        if (bite > 0 || fishTicks > 1200) {
            useRod(); // giật cần
            fishTicks = 0;
            fishTry = 0;
        }
    }

    private void useRod() {
        bot.gameMode.useItem(bot, bot.level(), bot.getMainHandItem(), net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    private static int nibble(net.minecraft.world.entity.projectile.FishingHook hook) {
        try {
            var field = net.minecraft.world.entity.projectile.FishingHook.class.getDeclaredField("nibble");
            field.setAccessible(true);
            return field.getInt(hook);
        } catch (ReflectiveOperationException e) {
            return -1;
        }
    }

    /** Cầm cần còn tốt; nếu không có thì chế, hoặc đi lấy ở kho. */
    private boolean holdRod() {
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).is(Items.FISHING_ROD) && Tools.healthy(items.get(i))) {
                Tools.hold(bot, i);
                return true;
            }
        }
        if (bot.fishing != null) bot.fishing.discard();
        if (Tools.craftRod(bot)) return false;
        if (chests.isEmpty() || bot.level() != chestLevel) {
            finish("cần câu sắp hỏng, thiếu 3 gậy + 2 dây và chưa có kho");
        } else {
            supply.addAll(chests);
        }
        return false;
    }

    private void fetchSupplies(ServerLevel level) {
        BlockPos chest = supply.peek();
        var container = HopperBlockEntity.getContainerAt(level, chest);
        if (container == null) { supply.poll(); path.clear(); return; }
        if (!Pathfinder.inReach(bot.blockPosition(), chest) || !path.isEmpty()) {
            if (path.isEmpty() && !plan(level, chest)) { supply.poll(); return; }
            walk();
            return;
        }
        supply.poll();
        if (!takeFrom(container, s -> s.is(Items.FISHING_ROD) && Tools.healthy(s), 1)) {
            takeFrom(container, s -> s.is(Items.STRING), 2 - Tools.count(bot, s -> s.is(Items.STRING)));
            takeFrom(container, s -> s.is(Items.STICK), 3 - Tools.count(bot, s -> s.is(Items.STICK)));
            takeFrom(container, s -> s.is(ItemTags.LOGS), 2 - Tools.count(bot, s -> s.is(ItemTags.LOGS)));
            if (!Tools.craftRod(bot)) {
                if (supply.isEmpty()) finish("kho không có cần câu hay đủ nguyên liệu");
                return;
            }
        }
        supply.clear();
    }

    private boolean takeFrom(Container container, Predicate<ItemStack> match, int amount) {
        boolean took = false;
        for (int i = 0; i < container.getContainerSize() && amount > 0; i++) {
            ItemStack s = container.getItem(i);
            if (s.isEmpty() || !match.test(s) || emptySlots() == 0) continue;
            ItemStack part = container.removeItem(i, Math.min(amount, s.getCount()));
            amount -= part.getCount();
            bot.getInventory().add(part);
            took = true;
        }
        container.setChanged();
        return took;
    }

    /** Mặt nước cách 3-6 ô; mỗi lần quăng trượt thì chọn ô khác. */
    private BlockPos findWater(ServerLevel level) {
        BlockPos o = bot.blockPosition();
        List<BlockPos> found = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-6, -4, -6), o.offset(6, 1, 6))) {
            double d = p.distSqr(o);
            if (d >= 9 && d <= 45 && level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.WATER)
                    && level.getBlockState(p.above()).isAir()) found.add(p.immutable());
        }
        if (found.isEmpty()) return null;
        found.sort(Comparator.comparingDouble(p -> Math.abs(p.distSqr(o) - 20)));
        return found.get(fishTry % found.size());
    }

    private void lookAt(BlockPos p) {
        Vec3 v = Vec3.atCenterOf(p).subtract(bot.getEyePosition());
        float yaw = (float) Math.toDegrees(Math.atan2(-v.x, v.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(v.y, Math.sqrt(v.x * v.x + v.z * v.z))) - 10;
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setXRot(pitch);
    }

    /** Tự ăn khi đói và đánh quái đứng sát. */
    private void survive() {
        if (bot.tickCount % 40 == 0 && bot.getFoodData().getFoodLevel() < 14) {
            var items = bot.getInventory().getNonEquipmentItems();
            for (int i = 0; i < items.size(); i++) {
                ItemStack s = items.get(i);
                if (s.has(DataComponents.FOOD)) {
                    items.set(i, s.finishUsingItem(bot.level(), bot));
                    break;
                }
            }
        }
        if (bot.tickCount % 15 == 0) {
            var mobs = bot.level().getEntitiesOfClass(Monster.class, bot.getBoundingBox().inflate(2.5),
                    m -> m.isAlive() && bot.hasLineOfSight(m));
            if (!mobs.isEmpty()) {
                bot.attack(mobs.get(0));
            }
        }
    }
}
