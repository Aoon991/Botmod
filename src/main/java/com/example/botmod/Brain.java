package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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
    private int remaining;
    private boolean depositing;
    private BlockPos target, digging, lastDug;
    private float progress;
    private int pickupWait;
    private final Deque<Pathfinder.Step> path = new ArrayDeque<>();
    private final Set<BlockPos> unreachable = new HashSet<>();

    public Brain(BotPlayer bot) { this.bot = bot; }

    public static boolean isOre(BlockState s) {
        return s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(BlockTags.GOLD_ORES) || s.is(BlockTags.DIAMOND_ORES) || s.is(BlockTags.REDSTONE_ORES)
                || s.is(BlockTags.LAPIS_ORES) || s.is(BlockTags.EMERALD_ORES);
    }

    public void start(String name, Predicate<BlockState> wanted, int amount) {
        stop();
        this.job = name;
        this.wanted = wanted;
        this.remaining = amount;
    }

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
            double d = p.distSqr(o);
            if (d >= bestDist || !level.hasChunkAt(p)) continue;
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
            finish("thiếu công cụ và nguyên liệu để đào " + state.getBlock().getName().getString()
                    + " (đưa tôi gỗ, đá cuội hoặc thỏi sắt)");
            return false;
        }
        if (!pos.equals(digging)) { digging = pos; progress = 0; }
        progress += state.getDestroyProgress(bot, level, pos);
        bot.swing(InteractionHand.MAIN_HAND, true);
        level.destroyBlockProgress(bot.getId(), pos, Math.min(9, (int) (progress * 10)));
        if (progress < 1) return false;
        level.destroyBlockProgress(bot.getId(), pos, -1);
        digging = null;
        if (!bot.gameMode.destroyBlock(pos)) { unreachable.add(pos); target = null; path.clear(); return false; }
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
        if (wanted == null) job = "đang rảnh";
    }

    /** Cất đồ, chỉ giữ công cụ tốt và một ít vật liệu. Trả về số món không cất được. */
    private int store(Container container) {
        int blocks = 32, logs = 8, planks = 16, sticks = 8, food = 16, leftover = 0;
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (s.isEmpty() || s.is(Items.CRAFTING_TABLE)) continue;
            if (s.isDamageableItem() && s.getMaxDamage() - s.getDamageValue() >= Tools.MIN_DURABILITY) continue;
            int keep = 0;
            if (s.has(DataComponents.FOOD)) { keep = Math.min(food, s.getCount()); food -= keep; }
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
                bot.swing(InteractionHand.MAIN_HAND, true);
            }
        }
    }
}
