package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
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
    public Area area;
    public final Set<BlockPos> placed = new HashSet<>(); // khối bot tự đặt, không đào lại
    public final Set<String> kho = new LinkedHashSet<>(); // tên các kho được gán
    private final Deque<BlockPos> toVisit = new ArrayDeque<>();

    private Predicate<BlockState> wanted;
    public boolean replant;                 // bật/tắt trồng lại cây
    private boolean digAll, fishing;
    private BlockPos fishSpot;
    private int fishTicks, fishTry, reelDelay;
    private boolean hookWet; // phao đã từng chạm nước ở lần quăng này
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

    // ---------- Ghi nhớ ----------
    public String order;               // lệnh đang làm, vd "dao sat"
    public boolean autoArmor = true;

    public int remaining() { return remaining; }
    public BlockPos fishSpot() { return fishing ? fishSpot : null; }
    public void resume(int amount, BlockPos spot) {
        if (amount > 0) remaining = amount;
        if (spot != null) fishSpot = spot;
        pause = 200; // chờ 10 giây cho chunk tải xong
    }

    // ---------- Giáp ----------
    private static int rank(ItemStack s) {
        if (s.isEmpty()) return 0;
        String name = itemPath(s);
        if (!(name.endsWith("_helmet") || name.endsWith("_chestplate") || name.endsWith("_leggings")
                || name.endsWith("_boots"))) return 0;
        String[] materials = {"leather", "golden", "chainmail", "copper", "turtle", "iron", "diamond", "netherite"};
        for (int i = 0; i < materials.length; i++) if (name.startsWith(materials[i] + "_")) return i + 1;
        return 0;
    }

    /** Tự mặc bộ giáp tốt nhất có trong túi. */
    private void wearArmor() {
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            ItemStack s = items.get(i);
            var equippable = s.get(DataComponents.EQUIPPABLE);
            if (equippable == null || rank(s) == 0 || !Tools.healthy(s)) continue;
            ItemStack worn = bot.getItemBySlot(equippable.slot());
            if (!worn.isEmpty() && Tools.healthy(worn) && rank(worn) >= rank(s)) continue;
            items.set(i, worn);
            bot.setItemSlot(equippable.slot(), s);
        }
    }

    public void takeOffArmor() {
        autoArmor = false;
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack worn = bot.getItemBySlot(slot);
            if (!worn.isEmpty() && bot.getInventory().add(worn.copy())) bot.setItemSlot(slot, ItemStack.EMPTY);
        }
    }

    // ---------- Cử động ----------
    private float wantYaw, wantPitch, fallSpeed, jumpT;
    private boolean aiming;
    private int pause, lidTicks;
    private BlockPos lid;
    private Vec3 jumpFrom;
    private Pathfinder.Step jumpStep;

    void swing() {
        bot.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
    }

    private void aim(Vec3 point) {
        Vec3 v = point.subtract(bot.getEyePosition());
        wantYaw = (float) Math.toDegrees(Math.atan2(-v.x, v.z));
        wantPitch = (float) -Math.toDegrees(Math.atan2(v.y, Math.sqrt(v.x * v.x + v.z * v.z)));
        aiming = true;
    }

    /** Quay đầu từ từ như người thật, không giật tức thì. */
    private void turn() {
        if (!aiming) return;
        float yaw = bot.getYRot() + Math.max(-30f, Math.min(30f, Mth.wrapDegrees(wantYaw - bot.getYRot())));
        float pitch = bot.getXRot() + Math.max(-20f, Math.min(20f, wantPitch - bot.getXRot()));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setXRot(pitch);
    }

    private boolean aligned() {
        return Math.abs(Mth.wrapDegrees(wantYaw - bot.getYRot())) < 12 && Math.abs(wantPitch - bot.getXRot()) < 12;
    }

    /** Mở nắp rương và chờ một chút. Trả về true khi có thể lấy/cất đồ. */
    private boolean openChest(ServerLevel level, BlockPos chest) {
        aim(Vec3.atCenterOf(chest));
        if (!chest.equals(lid)) {
            closeLid();
            if (!aligned()) return false;
            lid = chest;
            lidTicks = 16;
            swing();
            level.blockEvent(chest, level.getBlockState(chest).getBlock(), 1, 1);
        }
        return lidTicks == 0 || --lidTicks == 0;
    }

    private void closeLid() {
        if (lid != null) bot.level().blockEvent(lid, bot.level().getBlockState(lid).getBlock(), 1, 0);
        lid = null;
        lidTicks = 0;
    }

    /** Lúc rảnh thì nhìn người chơi đứng gần. */
    private void lookAround() {
        for (var player : bot.level().players()) {
            if (!(player instanceof BotPlayer) && player.distanceToSqr(bot) < 36) {
                aim(player.getEyePosition());
                return;
            }
        }
    }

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

    /** Mọi rương của các kho được gán, cùng thế giới với bot. */
    public List<BlockPos> chests() {
        List<BlockPos> all = new ArrayList<>();
        for (String name : kho) {
            Storage.Depot depot = Storage.ALL.get(name);
            if (depot != null && depot.level() == bot.level()) all.addAll(depot.chests());
        }
        return all;
    }

    public void deposit() {
        if (chests().isEmpty()) { BotMod.tell(bot, "chưa có kho. Dùng !bot gankho <bot> <kho>"); return; }
        depositing = true;
        target = null;
        path.clear();
        toVisit.clear();
        chests().stream().sorted(Comparator.comparingDouble(p -> p.distSqr(bot.blockPosition()))).forEach(toVisit::add);
    }

    private int emptySlots() {
        return (int) bot.getInventory().getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
    }

    public void stop() {
        if (digging != null) bot.level().destroyBlockProgress(bot.getId(), digging, -1);
        wanted = null;
        order = null;
        digAll = fishing = false;
        supply.clear();
        toPlant.clear();
        closeLid();
        bot.setSprinting(false);
        bot.setShiftKeyDown(false);
        jumpFrom = null;
        aiming = false;
        pause = 0;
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
        turn();
        if (autoArmor && bot.tickCount % 20 == 5) wearArmor();
        survive();
        if (bot.isUsingItem()) return; // đang ăn
        if (pause > 0) { pause--; return; }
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
        if (wanted == null) { lookAround(); return; }
        if (remaining <= 0) {
            finish("đã làm xong: " + job);
            if (!chests().isEmpty()) deposit();
            return;
        }
        // Túi gần đầy (còn 3 ô trở xuống): đi cất rồi quay lại làm tiếp
        if (emptySlots() <= 3) {
            if (!chests().isEmpty()) { deposit(); return; }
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
        if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) {
            bot.setShiftKeyDown(true); // khom người khi bắc cầu
            bot.setSprinting(false);
            aim(Vec3.atCenterOf(floor));
            if (!aligned()) return;
            if (!Safety.place(bot, floor)) { path.clear(); bot.setShiftKeyDown(false); return; }
            pause = 4;
            return;
        }
        Vec3 from = bot.position(), to = Vec3.atBottomCenterOf(step.pos());
        double dx = to.x - from.x, dz = to.z - from.z, flat = Math.sqrt(dx * dx + dz * dz);
        boolean sprint = path.size() > 8 && !bot.isShiftKeyDown();
        double speed = bot.isShiftKeyDown() ? 0.1 : sprint ? 0.28 : 0.216;
        bot.setSprinting(sprint);
        if (flat > 0.05) {
            wantYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            wantPitch = bot.isShiftKeyDown() ? 40 : 8;
            aiming = true;
        }
        if (jumpStep != step) jumpFrom = null;
        if (jumpFrom == null && to.y - from.y > 0.01) { jumpFrom = from; jumpStep = step; jumpT = 0; }
        Vec3 next;
        if (jumpFrom != null) { // nhảy lên bậc theo đường cong
            jumpT = Math.min(1, jumpT + 1f / 7);
            double h = Math.pow(jumpT, 1.5);
            next = new Vec3(Mth.lerp(h, jumpFrom.x, to.x),
                    Mth.lerp((double) jumpT, jumpFrom.y, to.y) + 0.6 * Math.sin(Math.PI * jumpT),
                    Mth.lerp(h, jumpFrom.z, to.z));
            if (jumpT >= 1) { next = to; jumpFrom = null; }
        } else if (flat > 0.01) {
            double k = Math.min(1, speed / flat);
            next = from.add(dx * k, 0, dz * k);
        } else { // rơi nhanh dần
            fallSpeed = Math.min(0.6f, fallSpeed + 0.08f);
            next = new Vec3(to.x, Math.max(to.y, from.y - fallSpeed), to.z);
        }
        bot.setDeltaMovement(Vec3.ZERO);
        bot.setPos(next.x, next.y, next.z);
        bot.fallDistance = 0;
        if (next.distanceTo(to) < 0.02) {
            path.poll();
            fallSpeed = 0;
            bot.setShiftKeyDown(false);
            if (path.isEmpty()) bot.setSprinting(false);
        }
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
        aim(Vec3.atCenterOf(pos));
        if (!aligned()) return false;
        swing();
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
        pause = 3;
        return true;
    }

    private void tickDeposit() {
        ServerLevel level = bot.level();
        BlockPos chest = toVisit.peek();
        if (chest == null) { finish("kho đã đầy hoặc không tới được, tôi dừng lại"); return; }
        var container = HopperBlockEntity.getContainerAt(level, chest);
        if (container == null) { toVisit.poll(); path.clear(); return; }
        if (!Pathfinder.inReach(bot.blockPosition(), chest) || !path.isEmpty()) {
            if (path.isEmpty() && !plan(level, chest)) { toVisit.poll(); return; }
            walk();
            return;
        }
        if (!openChest(level, chest)) return;
        toVisit.poll();
        int leftover = store(container);
        closeLid();
        if (leftover > 0) return; // còn đồ thừa: sang rương tiếp theo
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
                    aim(Vec3.atCenterOf(p));
                    swing();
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
            if (chests().isEmpty()) { if (emptySlots() == 0) finish("túi đầy mà chưa có kho"); }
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
            reelDelay = 0;
            if (++fishTicks < 20) return;
            BlockPos water = findWater(level);
            if (water == null) { finish("không thấy mặt nước đủ gần để câu"); return; }
            lookAt(water);
            if (!aligned()) return;
            useRod(); // quăng cần
            fishTicks = 0;
            hookWet = false;
            job = "câu cá: đang quăng";
            return;
        }
        fishTicks++;
        BlockPos at = hook.blockPosition();
        if (hook.isInWater() || !level.getFluidState(at).isEmpty() || !level.getFluidState(at.below()).isEmpty()
                && hook.getY() - at.getY() < 0.3) {
            if (!hookWet) job = "câu cá: đang chờ cá cắn";
            hookWet = true;
            fishTry = 0;
        }
        if (!hookWet) {
            if (fishTicks > 60) { // chưa từng chạm nước: quăng trượt thật
                useRod();
                fishTicks = 0;
                if (++fishTry > 10) finish("quăng cần không tới nước, hãy đặt tôi sát mép nước");
            }
            return;
        }
        int bite = nibble(hook);
        if (bite < 0) { finish("bản game này không cho đọc tín hiệu cá cắn"); return; }
        if (bite > 0 && reelDelay == 0) {
            reelDelay = 4 + bot.getRandom().nextInt(5); // phản xạ như người thật
            job = "câu cá: cá cắn câu!";
        }
        // chỉ giật cần khi cá đã cắn; 3 phút không có gì thì quăng lại
        if ((reelDelay > 0 && --reelDelay == 0) || fishTicks > 3600) {
            useRod();
            fishTicks = 0;
        }
    }

    private void useRod() {
        swing();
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
        if (chests().isEmpty()) {
            finish("cần câu sắp hỏng, thiếu 3 gậy + 2 dây và chưa có kho");
        } else {
            supply.addAll(chests());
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
        if (!openChest(level, chest)) return;
        supply.poll();
        closeLid();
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
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-8, -4, -8), o.offset(8, 1, 8))) {
            double d = p.distSqr(o);
            if (d >= 4 && d <= 70 && level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.WATER)
                    && level.getBlockState(p.above()).isAir()) found.add(p.immutable());
        }
        if (found.isEmpty()) return null;
        found.sort(Comparator.comparingDouble(p -> Math.abs(p.distSqr(o) - 20)));
        return found.get(fishTry % found.size());
    }

    private void lookAt(BlockPos p) {
        aim(Vec3.atCenterOf(p));
        // mỗi lần trượt thì đổi độ cao quăng
        float[] offsets = {-10, 5, 18, -20, 30};
        wantPitch += offsets[fishTry % offsets.length];
    }

    /** Tự ăn khi đói và đánh quái đứng sát. */
    private void survive() {
        if (bot.isUsingItem()) return;
        if (bot.tickCount % 40 == 0 && bot.getFoodData().getFoodLevel() < 14) {
            var items = bot.getInventory().getNonEquipmentItems();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).has(DataComponents.FOOD)) {
                    Tools.hold(bot, i);
                    bot.startUsingItem(InteractionHand.MAIN_HAND); // ăn có hoạt ảnh
                    return;
                }
            }
        }
        if (bot.tickCount % 15 == 0) {
            var mobs = bot.level().getEntitiesOfClass(Monster.class, bot.getBoundingBox().inflate(2.5),
                    m -> m.isAlive() && bot.hasLineOfSight(m));
            if (!mobs.isEmpty()) {
                var items = bot.getInventory().getNonEquipmentItems();
                for (int i = 0; i < items.size(); i++) { // có kiếm thì cầm kiếm
                    if (items.get(i).is(ItemTags.SWORDS)) { Tools.hold(bot, i); break; }
                }
                aim(mobs.get(0).getEyePosition());
                bot.attack(mobs.get(0));
                swing();
            }
        }
    }
}
