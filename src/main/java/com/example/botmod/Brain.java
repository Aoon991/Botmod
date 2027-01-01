package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.LightLayer;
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
    private Predicate<BlockState> wanted;
    public boolean replant;                 // bật/tắt trồng lại cây
    private boolean digAll, fishing, farming, patient;
    private int idleWait;
    private BlockPos farmTarget;
    private boolean warnedSeeds, hasSeeds;
    private final Map<BlockPos, Block> lastCrop = new HashMap<>();
    public final Set<BlockPos> sealed = new HashSet<>();   // khối lấp nước/lava, sẽ đào lại
    private final Map<BlockPos, Integer> drops = new HashMap<>(); // chỗ vừa đào, chờ gom đồ

    public boolean mining() { return wanted != null && !patient; }

    private final Set<BlockPos> overhead = new HashSet<>(); // khối trên đầu cần dọn
    private final Set<String> askedRepair = new HashSet<>();
    private boolean retried, warnedBlocks, warnedTorch;
    private final List<BlockPos> candidates = new ArrayList<>();
    private int scannedAt;
    int lastRestock = -1;
    final Set<BlockPos> cannotDig = new HashSet<>(); // đường đi không được đào qua ô này
    final Map<Object, Integer> noToolUntil = new HashMap<>(); // tạm ngưng tìm công cụ không có

    void warnNoBlocks() {
        if (warnedBlocks) return;
        warnedBlocks = true;
        BotMod.tell(bot, "kho không còn đá cuội hay đất để lấp nước, lava");
    }

    /** Khối còn sót ngay trên đầu (tầm với): đào trước, từ cao xuống. */
    private BlockPos overheadBlock(ServerLevel level) {
        BlockPos feet = bot.blockPosition();
        for (int dy = 4; dy >= 2; dy--) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = feet.offset(dx, dy, dz);
                    if (unreachable.contains(p) || scaffold.contains(p) || !Pathfinder.inReach(feet, p)
                            || level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                            || !Pathfinder.diggable(bot, p)) continue;
                    overhead.add(p);
                    return p;
                }
            }
        }
        return null;
    }

    /** Lấp các ô nước, lava lộ ra gần bot trong khu vực. */
    private void fillFluid() {
        if (area == null) return;
        ServerLevel level = bot.level();
        BlockPos o = bot.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-4, -3, -4), o.offset(4, 3, 4))) {
            if (!area.contains(level, p) || level.getFluidState(p).isEmpty() || !Pathfinder.inReach(o, p)
                    || !level.getBlockState(p).canBeReplaced() || p.equals(o) || p.equals(o.above())) continue;
            boolean exposed = false;
            for (Direction dir : Direction.values()) {
                if (level.getBlockState(p.relative(dir)).isAir()) exposed = true;
            }
            if (!exposed) continue;
            if (Safety.blocks(bot) == 0) { warnNoBlocks(); return; }
            aim(Vec3.atCenterOf(p));
            Safety.seal(bot, p.immutable());
            return;
        }
    }

    /** Đặt đuốc vào chỗ tối quái có thể sinh ra (đuốc cách nhau khoảng 10 ô). */
    private void placeTorch() {
        if (area == null) return;
        ServerLevel level = bot.level();
        BlockPos o = bot.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-4, -3, -4), o.offset(4, 3, 4))) {
            if (!(area.contains(level, p) || area.contains(level, p.below())) || !Pathfinder.inReach(o, p)
                    || !level.getBlockState(p).isAir() || level.getBrightness(LightLayer.BLOCK, p) > 3
                    || !Blocks.TORCH.defaultBlockState().canSurvive(level, p)) continue;
            Predicate<ItemStack> torch = s -> s.is(Items.TORCH);
            if (Tools.count(bot, torch) == 0 && !Storage.fetch(bot, torch, 32)) Tools.craftTorches(bot);
            for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
                if (!torch.test(s)) continue;
                aim(Vec3.atCenterOf(p));
                level.setBlockAndUpdate(p.immutable(), Blocks.TORCH.defaultBlockState());
                s.shrink(1);
                swing();
                return;
            }
            if (!warnedTorch) {
                warnedTorch = true;
                BotMod.tell(bot, "thiếu than và gỗ để làm đuốc");
            }
            return;
        }
    }

    private static boolean isTool(ItemStack s) {
        return s.is(ItemTags.PICKAXES) || s.is(ItemTags.AXES) || s.is(ItemTags.SHOVELS) || s.is(ItemTags.HOES)
                || s.is(ItemTags.SWORDS) || s.is(Items.FISHING_ROD);
    }

    private static boolean hasMending(ItemStack s) {
        return s.getEnchantments().keySet().stream()
                .anyMatch(h -> h.getRegisteredName().equals("minecraft:mending"));
    }

    /** Đồ có Mending còn dưới 10 độ bền: dùng EXP chung sửa đầy (1 điểm = 2 độ bền). */
    private void mend() {
        if (!Storage.ready) return;
        ItemStack[] held = {bot.getMainHandItem(), bot.getOffhandItem()};
        List<ItemStack> candidatesToMend = new ArrayList<>(Arrays.asList(held));
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) if (isTool(s)) candidatesToMend.add(s);
        for (ItemStack s : candidatesToMend) {
            if (s.isEmpty() || !s.isDamageableItem() || Tools.healthy(s) || !hasMending(s)) continue;
            int cost = (s.getDamageValue() + 1) / 2;
            if (Storage.xp < cost) continue; // chưa đủ EXP: không sửa dở dang
            Storage.xp -= cost;
            s.setDamageValue(0);
            noToolUntil.clear();
            BotMod.tell(bot, "đã sửa " + s.getHoverName().getString() + " bằng " + cost + " EXP chung");
        }
    }

    /** Công cụ sắp hỏng: loại thường thì ghép hai cái, loại phù phép thì nhờ người chơi sửa. */
    private void maintainTools() {
        var items = bot.getInventory().getNonEquipmentItems();
        Set<String> broken = new HashSet<>();
        for (int i = 0; i < items.size(); i++) {
            ItemStack worn = items.get(i);
            if (worn.isEmpty() || !isTool(worn) || Tools.healthy(worn)) continue;
            String name = worn.getHoverName().getString();
            if (worn.isEnchanted()) {
                broken.add(name);
                if (!askedRepair.contains(name)) {
                    BotMod.tell(bot, "nhờ bạn sửa giúp " + name + " (còn "
                            + (worn.getMaxDamage() - worn.getDamageValue()) + " độ bền), tôi giữ trong túi");
                }
                continue;
            }
            Predicate<ItemStack> partner = s -> s != worn && s.is(worn.getItem()) && !s.isEnchanted()
                    && s.getDamageValue() > 0;
            if (Tools.count(bot, partner) == 0) Storage.fetch(bot, partner, 1);
            for (ItemStack other : items) {
                if (other.isEmpty() || !partner.test(other)) continue;
                int max = worn.getMaxDamage();
                int left = Math.min(max, (max - worn.getDamageValue()) + (max - other.getDamageValue()) + max / 20);
                ItemStack merged = worn.copy(); // giữ tên đã đặt
                merged.setDamageValue(max - left);
                other.shrink(1);
                items.set(i, merged);
                break;
            }
        }
        askedRepair.clear(); // chỉ nhắc lại khi đã sửa rồi lại hỏng
        askedRepair.addAll(broken);
    }

    private boolean isTarget(ServerLevel level, BlockPos p) {
        BlockState st = level.getBlockState(p);
        if (overhead.contains(p)) return !st.isAir() && st.getFluidState().isEmpty();
        if (sealed.contains(p)) return !patient && !st.isAir() && st.getFluidState().isEmpty();
        return wanted.test(st) && !placed.contains(p);
    }

    /** Gom đồ rơi mà không phải đứng chờ. */
    private void collectDrops() {
        for (var it = drops.entrySet().iterator(); it.hasNext(); ) {
            var drop = it.next();
            drop.setValue(drop.getValue() - 1);
            if (drop.getValue() > 0) continue;
            for (ItemEntity item : bot.level().getEntitiesOfClass(ItemEntity.class,
                    new net.minecraft.world.phys.AABB(drop.getKey()).inflate(5))) {
                item.playerTouch(bot);
            }
            it.remove();
        }
    }

    /** Dưới khối này phải có nền trong vòng 3 ô, không có nước hay dung nham. */
    private boolean safeBelow(ServerLevel level, BlockPos p) {
        for (int i = 1; i <= 3; i++) {
            BlockPos q = p.below(i);
            if (!level.getFluidState(q).isEmpty()) return false;
            if (!level.getBlockState(q).getCollisionShape(level, q).isEmpty()) return true;
        }
        return false;
    }

    /** Đang ở trong lava hoặc sắp hết hơi: nhảy tới chỗ khô gần nhất. */
    private boolean escape() {
        if (!bot.isInLava() && !(bot.isUnderWater() && bot.getAirSupply() <= 120)) return false;
        ServerLevel level = bot.level();
        BlockPos o = bot.blockPosition(), best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(o.offset(-6, -3, -6), o.offset(6, 12, 6))) {
            double score = p.distSqr(o);
            if (score >= bestScore || !Pathfinder.passable(level, p) || !Pathfinder.passable(level, p.above())) continue;
            BlockPos floor = p.below();
            if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) continue;
            best = p.immutable();
            bestScore = score;
        }
        if (best == null) return false;
        Vec3 to = Vec3.atBottomCenterOf(best);
        bot.setPos(to.x, to.y, to.z);
        path.clear();
        target = null;
        pause = 10;
        BotMod.tell(bot, "gặp nguy hiểm, tôi thoát lên chỗ khô");
        return true;
    }

    public final Set<BlockPos> scaffold = new HashSet<>(); // khối đặt tạm để leo lên

    public boolean farming() { return farming; }
    private BlockPos fishSpot;
    private int fishTicks, fishTry, reelDelay;
    private boolean hookWet; // phao đã từng chạm nước ở lần quăng này
    private final Map<BlockPos, String> toPlant = new HashMap<>();
    private int remaining;
    private BlockPos target, digging;
    private float progress;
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
                EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
            ItemStack worn = bot.getItemBySlot(slot);
            if (!worn.isEmpty() && bot.getInventory().add(worn.copy())) bot.setItemSlot(slot, ItemStack.EMPTY);
        }
    }

    // ---------- Cử động ----------
    private float wantYaw, wantPitch, fallSpeed, jumpT;
    private boolean aiming;
    private int pause;
    private Vec3 jumpFrom;
    private Pathfinder.Step jumpStep;

    // ---------- Tự vệ trước quái tầm xa ----------
    private LivingEntity threat;
    private int fightTicks, attackWait, goldenWait, ignoredId = -1;
    private boolean warnedNoTool;

    private boolean ranged(LivingEntity mob) {
        return mob instanceof RangedAttackMob || bot.distanceTo(mob) > 4;
    }

    /** Ưu tiên quái bắn xa, sau đó tới quái áp sát. */
    private LivingEntity findThreat() {
        LivingEntity by = bot.getLastHurtByMob();
        boolean valid = by != null && by.isAlive() && by instanceof Enemy && by.getId() != ignoredId
                && by.level() == bot.level() && bot.distanceTo(by) < 32;
        if (valid && ranged(by)) return by;
        var near = bot.level().getEntitiesOfClass(Monster.class, bot.getBoundingBox().inflate(3), m -> {
            String type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).getPath();
            // không chủ động gây sự với quái trung lập
            return m.isAlive() && m.getId() != ignoredId && !type.equals("enderman")
                    && !type.equals("zombified_piglin") && bot.hasLineOfSight(m);
        });
        if (!near.isEmpty()) return near.get(0);
        return valid ? by : null;
    }

    private boolean fight() {
        if (attackWait > 0) attackWait--;
        LivingEntity found = threat == null || !ranged(threat) ? findThreat() : null;
        if (found != null && found != threat && (threat == null || ranged(found))) {
            threat = found;
            fightTicks = 0;
            path.clear();
            if (digging != null) bot.level().destroyBlockProgress(bot.getId(), digging, -1);
            digging = null;
            if (bot.fishing != null) bot.fishing.discard();
            if (ranged(found)) BotMod.tell(bot, "bị " + found.getName().getString() + " bắn, tôi đánh trả");
        }
        if (threat == null) return false;
        boolean gone = !threat.isAlive() || threat.isRemoved() || threat.level() != bot.level();
        if (gone || ++fightTicks > 400 || bot.distanceTo(threat) > 32) {
            if (!gone) ignoredId = threat.getId(); // không với tới: bỏ qua con này
            threat = null;
            lowerShield();
            path.clear();
            target = null;
            return false;
        }
        if (fightTicks % 20 == 1) equipShield();
        holdWeapon(fightTicks % 20 == 1);
        if (bot.distanceTo(threat) <= 3 && bot.hasLineOfSight(threat)) {
            path.clear();
            bot.setSprinting(false);
            aim(threat.getEyePosition());
            if (attackWait == 0 && aligned()) {
                lowerShield(); // hạ khiên để đánh
                bot.attack(threat);
                swing();
                attackWait = 14;
            } else raiseShield();
            return true;
        }
        if (ranged(threat)) raiseShield();
        if (fightTicks % 20 == 1) {
            path.clear();
            var steps = Pathfinder.find(bot, threat.blockPosition(), 2.6);
            if (steps != null) path.addAll(steps);
        }
        if (!path.isEmpty()) walk();
        aim(threat.getEyePosition()); // luôn quay khiên về phía quái
        return true;
    }

    private void holdWeapon(boolean fetch) {
        if (fetch && Tools.count(bot, s -> s.is(ItemTags.SWORDS)) == 0) {
            Storage.fetch(bot, s -> s.is(ItemTags.SWORDS) && Tools.healthy(s), 1);
        }
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).is(ItemTags.SWORDS)) { Tools.hold(bot, i); return; }
        }
    }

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
        float yaw = bot.getYRot() + Math.max(-60f, Math.min(60f, Mth.wrapDegrees(wantYaw - bot.getYRot())));
        float pitch = bot.getXRot() + Math.max(-45f, Math.min(45f, wantPitch - bot.getXRot()));
        bot.setYRot(yaw);
        bot.setYHeadRot(yaw);
        bot.setXRot(pitch);
    }

    private boolean aligned() {
        return Math.abs(Mth.wrapDegrees(wantYaw - bot.getYRot())) < 25 && Math.abs(wantPitch - bot.getXRot()) < 25;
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
                && !st.is(Blocks.TORCH) && !st.is(Blocks.WALL_TORCH) && st.getBlock().defaultDestroyTime() >= 0 && !st.hasBlockEntity(), Integer.MAX_VALUE);
        digAll = true;
    }

    /** Tiều Phu: chặt gỗ, trồng lại, hết cây thì chờ cây mọc. */
    public void startLumber() {
        start("Tiều Phu", st -> st.is(BlockTags.LOGS), Integer.MAX_VALUE);
        replant = patient = true;
    }

    /** Nông Dân: thu hoạch, gieo hạt, cuốc đất, đặt nước trong khu vực. */
    public void startFarm() {
        stop();
        job = "Nông Dân";
        farming = true;
    }

    public void startFishing() {
        stop();
        job = "Ngư Dân";
        fishing = true;
        fishSpot = bot.blockPosition();
    }

    public boolean mayClear(BlockState st) { return digAll && wanted != null && wanted.test(st); }

    public void stop() {
        if (digging != null) bot.level().destroyBlockProgress(bot.getId(), digging, -1);
        wanted = null;
        farming = patient = replant = false;
        overhead.clear();
        dismantling = false;
        stuck.clear();
        candidates.clear();
        noToolUntil.clear();
        cannotDig.clear();
        retried = warnedBlocks = warnedTorch = false;
        farmTarget = null;
        idleWait = 0;
        warnedSeeds = false;

        threat = null;
        bot.stopUsingItem();
        warnedNoTool = false;
        order = null;
        digAll = fishing = false;
        toPlant.clear();
        bot.setSprinting(false);
        bot.setShiftKeyDown(false);
        jumpFrom = null;
        aiming = false;
        pause = 0;
        if (bot.fishing != null) bot.fishing.discard();
        target = digging = null;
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
        if (bot.tickCount % 20 == 11) { mend(); Storage.collectXp(bot); }
        turn();
        collectDrops();
        if (bot.tickCount % 10 == 7) closeDoors();
        if (autoArmor && bot.tickCount % 20 == 5) wearArmor();
        survive();
        if (eating()) return;
        if (escape()) return;
        if (fight()) return; // ưu tiên hơn công việc
        if (pause > 0) { pause--; return; }
        if (path.isEmpty() && removeScaffold()) return;
        if (bot.tickCount % 100 == 13) maintainTools();
        if (bot.tickCount % 10 == 4 && mining()) fillFluid();
        if (bot.tickCount % 40 == 3 && wanted != null) placeTorch();
        // Ngư Dân, Nông Dân: còn giàn đỡ sót lại thì dọn khi đang ở chỗ làm
        if (fishing || farming) {
            if (!dismantling && bot.tickCount % 100 == 50 && path.isEmpty()
                    && (farming || Pathfinder.inReach(Pathfinder.feet(bot), fishSpot))) startDismantle();
            if (dismantling) {
                if (!dismantle()) { dismantling = false; path.clear(); }
                return;
            }
        }
        if (fishing) { tickFish(); return; }
        if (farming) { tickFarm(); return; }
        if (bot.tickCount % 20 == 0) plantSaplings();
        if (wanted == null) { lookAround(); return; }
        if (idleWait > 0) { // Tiều Phu chờ cây lớn, gom mầm rơi quanh đó
            if (--idleWait % 40 == 0) {
                for (ItemEntity item : bot.level().getEntitiesOfClass(ItemEntity.class, bot.getBoundingBox().inflate(8),
                        e -> isSapling(itemPath(e.getItem())))) item.playerTouch(bot);
            }
            return;
        }
        if (dismantling) {
            if (!dismantle()) { dismantling = false; target = null; path.clear(); }
            return;
        }
        if (remaining <= 0) {
            if (startDismantle()) return; // dọn giàn trước khi nghỉ
            finish("đã làm xong: " + job);
            return;
        }
        ServerLevel level = bot.level();
        if (area == null || area.level() != level) { finish("tôi không ở cùng thế giới với khu vực"); return; }
        if (target == null || !isTarget(level, target)) {
            path.clear();
            target = mining() ? overheadBlock(level) : null;
            if (target == null) target = search(level);
            if ((target == null || leaving(target)) && startDismantle()) return;
            if (target == null && !patient && !retried && !unreachable.isEmpty()) {
                retried = true;       // rà lại một lượt những khối đã bỏ qua
                unreachable.clear();
                candidates.clear();
                return;
            }
            if (target == null && patient) {
                unreachable.clear();
                idleWait = 400;
                return;
            }
            if (target == null) finish(unreachable.isEmpty() ? "không còn gì trong khu vực cho việc: " + job
                    : "còn " + unreachable.size() + " khối tôi không tới hoặc không đào được");
            return;
        }
        if (Pathfinder.inReach(Pathfinder.feet(bot), target) && path.isEmpty()) {
            if (!Safety.secure(bot, target)) { unreachable.add(target); target = null; return; }
            if (mine(target)) { if (!overhead.remove(target)) remaining--; target = null; }
            return;
        }
        if (path.isEmpty() && !plan(level, target)) {
            unreachable.add(target);
            target = null;
            pause = 5;
            return;
        }
        walk();
    }

    private BlockPos search(ServerLevel level) {
        if (bot.tickCount - scannedAt > 600) candidates.clear(); // thỉnh thoảng quét lại (cây mọc, cát rơi)
        BlockPos best = nearest(level);
        if (best != null) return best;
        scannedAt = bot.tickCount;
        for (BlockPos p : BlockPos.betweenClosed(area.min(), area.max())) {
            if (level.hasChunkAt(p) && isTarget(level, p) && !unreachable.contains(p)) candidates.add(p.immutable());
        }
        return nearest(level);
    }

    /** Mục tiêu gần nhất (đào hết: cao nhất trước). Bỏ dần các mục không còn hợp lệ. */
    private BlockPos nearest(ServerLevel level) {
        BlockPos o = bot.blockPosition();
        while (!candidates.isEmpty()) {
            int best = 0;
            double bestDist = Double.MAX_VALUE;
            int bestY = Integer.MIN_VALUE;
            for (int i = 0; i < candidates.size(); i++) {
                BlockPos p = candidates.get(i);
                int y = digAll ? p.getY() : 0;
                double dist = p.distSqr(o);
                if (y > bestY || y == bestY && dist < bestDist) {
                    best = i;
                    bestY = y;
                    bestDist = dist;
                }
            }
            BlockPos p = candidates.get(best);
            if (level.hasChunkAt(p) && isTarget(level, p) && !unreachable.contains(p)) return p;
            candidates.set(best, candidates.get(candidates.size() - 1));
            candidates.remove(candidates.size() - 1);
        }
        return null;
    }

    private boolean plan(ServerLevel level, BlockPos goal) {
        List<Pathfinder.Step> found = Pathfinder.find(bot, goal);
        if (found == null || found.isEmpty()) return false;
        path.addAll(found);
        return true;
    }

    private final Set<BlockPos> openedDoors = new HashSet<>();

    private void open(ServerLevel level, BlockPos p, boolean value) {
        BlockState st = level.getBlockState(p);
        if (!Pathfinder.openable(st) || st.getValue(BlockStateProperties.OPEN) == value) return;
        level.setBlock(p, st.setValue(BlockStateProperties.OPEN, value), 10);
        if (value) openedDoors.add(p.immutable());
    }

    /** Đi qua rồi thì đóng cửa lại. */
    private void closeDoors() {
        for (var it = openedDoors.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            if (p.distSqr(bot.blockPosition()) <= 6) continue;
            open(bot.level(), p, false);
            it.remove();
        }
    }

    private void walk() {
        ServerLevel level = bot.level();
        Pathfinder.Step step = path.peek();
        if (step == null) return;
        for (BlockPos cell : step.clear()) {
            open(level, cell, true);
            if (Pathfinder.passable(level, cell)) continue;
            if (!Pathfinder.diggable(bot, cell) || !Safety.secure(bot, cell)) { path.clear(); return; }
            mine(cell);
            return;
        }
        BlockPos floor = step.pos().below();
        if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) {
            if (floor.equals(Pathfinder.feet(bot)) && step.pos().getX() == floor.getX()
                    && step.pos().getZ() == floor.getZ()) { // nhảy lên rồi đặt khối dưới chân
                Vec3 up = Vec3.atBottomCenterOf(step.pos());
                aim(Vec3.atCenterOf(floor));
                if (!aligned()) return;
                bot.setPos(up.x, up.y, up.z);
                if (!Safety.place(bot, floor)) { path.clear(); return; }
                scaffold.add(floor.immutable());
                path.poll();
                pause = 6;
                return;
            }
            bot.setShiftKeyDown(true); // khom người khi bắc cầu
            bot.setSprinting(false);
            aim(Vec3.atCenterOf(floor));
            if (!aligned()) return;
            if (!Safety.place(bot, floor)) { path.clear(); bot.setShiftKeyDown(false); return; }
            scaffold.add(floor.immutable());
            pause = 4;
            return;
        }
        Vec3 from = bot.position(), to = Vec3.atBottomCenterOf(step.pos());
        double dx = to.x - from.x, dz = to.z - from.z, flat = Math.sqrt(dx * dx + dz * dz);
        boolean sprint = path.size() > 8 && !bot.isShiftKeyDown() && !blocking();
        double speed = bot.isShiftKeyDown() ? 0.1 : blocking() ? 0.13 : sprint ? 0.28 : 0.216;
        bot.setSprinting(sprint);
        if (flat > 0.05) {
            wantYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            wantPitch = bot.isShiftKeyDown() ? 40 : 8;
            aiming = true;
        }
        if (jumpStep != step) jumpFrom = null;
        boolean climbing = flat < 0.05 && level.getBlockState(bot.blockPosition()).getBlock() instanceof LadderBlock;
        if (jumpFrom == null && !climbing && to.y - from.y > 0.6) { jumpFrom = from; jumpStep = step; jumpT = 0; }
        Vec3 next;
        if (climbing) { // trèo thang
            next = new Vec3(to.x, from.y + Math.max(-0.15, Math.min(0.15, to.y - from.y)), to.z);
        } else if (jumpFrom != null) { // nhảy lên bậc theo đường cong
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
        BlockPos feet = Pathfinder.feet(bot);
        if (pos.getX() == feet.getX() && pos.getZ() == feet.getZ() && pos.getY() < feet.getY()
                && !safeBelow(level, pos)) {
            Safety.seal(bot, pos.below()); // lót nền trước khi đào dưới chân
            if (!safeBelow(level, pos)) {
                cannotDig.add(pos.immutable());
                unreachable.add(pos);
                target = null;
                path.clear();
                return false;
            }
        }
        if (!Tools.equip(bot, state)) {
            if (digAll || !pos.equals(target) || overhead.contains(pos)) {
                if (!warnedNoTool) {
                    warnedNoTool = true;
                    BotMod.tell(bot, "thiếu công cụ cho " + state.getBlock().getName().getString()
                            + ", tôi bỏ qua. Hãy bỏ cuốc, xẻng, rìu vào kho chung");
                }
                cannotDig.add(pos.immutable());
                unreachable.add(pos); target = null; path.clear(); return false;
            }
            finish("thiếu công cụ và nguyên liệu để đào " + state.getBlock().getName().getString()
                    + " (đưa tôi gỗ, đá cuội hoặc thỏi sắt)");
            return false;
        }
        aim(Vec3.atCenterOf(pos));
        if (!aligned()) return false;
        swing();
        if (!pos.equals(digging)) { digging = pos; progress = 0; }
        progress += state.getDestroyProgress(bot, level, pos) * 2.5f; // đào nhanh hơn
        level.destroyBlockProgress(bot.getId(), pos, Math.min(9, (int) (progress * 10)));
        if (progress < 1) return false;
        level.destroyBlockProgress(bot.getId(), pos, -1);
        digging = null;
        String sapling = replant && !digAll && state.is(BlockTags.LOGS)
                && !level.getBlockState(pos.below()).is(BlockTags.LOGS) ? saplingFor(path(state)) : null;
        if (!bot.gameMode.destroyBlock(pos)) { unreachable.add(pos); target = null; path.clear(); return false; }
        if (sapling != null) toPlant.put(pos.immutable(), sapling);
        drops.put(pos.immutable(), 12);
        sealed.remove(pos);
        pause = 1;
        return true;
    }

    // ---------- Lấy đồ từ kho chung ----------

    /** Hết khối bắc cầu thì lấy thêm từ kho. */
    private void restock() {
        int have = Safety.blocks(bot);
        if (have < 16) Storage.fetch(bot, Safety::isBuilding, 64 - have);
    }

    private static boolean safeFood(ItemStack s) {
        if (!s.has(DataComponents.FOOD)) return false;
        String n = itemPath(s);
        return !(n.equals("rotten_flesh") || n.equals("spider_eye") || n.equals("pufferfish")
                || n.equals("poisonous_potato") || n.equals("chorus_fruit") || n.contains("golden_apple"));
    }

    /** Ô giáp trống thì lấy món tốt nhất trong kho. */
    private void fetchArmor() {
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            if (!bot.getItemBySlot(slot).isEmpty()) continue;
            Predicate<ItemStack> fits = s -> {
                var e = s.get(DataComponents.EQUIPPABLE);
                return e != null && e.slot() == slot && rank(s) > 0 && Tools.healthy(s);
            };
            if (Tools.count(bot, fits) > 0) continue;
            Storage.ALL.stream().map(e -> e.item).filter(i -> !i.isEnchanted() && fits.test(i))
                    .max(Comparator.comparingInt(Brain::rank))
                    .ifPresent(best -> Storage.fetch(bot, i -> ItemStack.isSameItemSameComponents(i, best), 1));
        }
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
            if (!replant || area == null || !area.contains(level, p) || !Pathfinder.inReach(Pathfinder.feet(bot), p)
                    || !level.getBlockState(p).canBeReplaced()) continue;
            Predicate<ItemStack> same = s -> itemPath(s).equals(spot.getValue());
            if (Tools.count(bot, same) == 0) Storage.fetch(bot, same, 8);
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
        if (!Pathfinder.inReach(Pathfinder.feet(bot), fishSpot) || !path.isEmpty()) {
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
        if (Storage.fetch(bot, s -> s.is(Items.FISHING_ROD) && Tools.healthy(s), 1)) return false;
        if (Tools.craftRod(bot)) return false;
        finish("hết cần câu, kho chung không có cần hay đủ 3 gậy + 2 dây");
        return false;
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
        if (eating()) return;
        if (goldenWait > 0) goldenWait--;
        if (autoArmor && bot.tickCount % 100 == 7) { fetchArmor(); equipShield(); }
        if (bot.tickCount % 20 != 0) return;
        boolean low = bot.getHealth() <= 8;
        if (threat != null && !low) return; // đang đánh thì chỉ ăn khi máu thấp
        if (low && goldenWait == 0 && eat(f -> itemPath(f).equals("golden_apple"))) {
            goldenWait = 300;
            return;
        }
        int food = bot.getFoodData().getFoodLevel();
        boolean hurt = bot.getHealth() < bot.getMaxHealth();
        if (food < 14 || hurt && food < 20) { // no bụng thì máu mới hồi nhanh
            eatBest();
        }
    }

    private static float quality(ItemStack s) {
        var f = s.get(DataComponents.FOOD);
        return f == null ? 0 : f.nutrition() + f.saturation();
    }

    /** Ăn món ngon nhất, so cả túi bot lẫn kho chung. */
    private void eatBest() {
        float inBag = 0;
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (!s.isEmpty() && safeFood(s)) inBag = Math.max(inBag, quality(s));
        }
        var stored = Storage.ALL.stream().map(e -> e.item).filter(i -> !i.isEnchanted() && safeFood(i))
                .max(Comparator.comparingDouble(Brain::quality));
        if (stored.isPresent() && quality(stored.get()) > inBag) {
            ItemStack best = stored.get().copy();
            if (Storage.fetch(bot, i -> ItemStack.isSameItemSameComponents(i, best), 16)) inBag = quality(best);
        }
        float wantedQuality = inBag;
        eat(s -> safeFood(s) && quality(s) >= wantedQuality);
    }

    // ---------- Giàn đỡ ----------

    /** Đã đi xuống thấp hơn khối mình đặt thì phá nó đi. */
    private boolean removeScaffold() {
        ServerLevel level = bot.level();
        for (var it = scaffold.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            if (!level.hasChunkAt(p)) continue;
            BlockState state = level.getBlockState(p);
            if (state.isAir() || !state.getFluidState().isEmpty() || unreachable.contains(p)) {
                it.remove();
                continue;
            }
            if (p.getY() < bot.blockPosition().getY() || !Pathfinder.inReach(Pathfinder.feet(bot), p)) continue;
            if (!Tools.equip(bot, state)) { it.remove(); continue; }
            if (mine(p)) { it.remove(); placed.remove(p); }
            return true;
        }
        return false;
    }

    private boolean dismantling;
    private final Set<BlockPos> stuck = new HashSet<>(); // khối giàn đỡ chưa phá được

    public boolean dismantling() { return dismantling; }

    private boolean startDismantle() {
        if (scaffold.stream().noneMatch(p -> !stuck.contains(p) && bot.level().hasChunkAt(p))) return false;
        dismantling = true;
        target = null;
        path.clear();
        return true;
    }

    /** Còn đang leo tiếp ngay tại chỗ thì giữ giàn, đi chỗ khác thì dỡ trước. */
    private boolean leaving(BlockPos next) {
        BlockPos feet = bot.blockPosition();
        if (Pathfinder.inReach(feet, next)) return false;
        return !(next.getY() > feet.getY() && Math.abs(next.getX() - feet.getX()) <= 2
                && Math.abs(next.getZ() - feet.getZ()) <= 2);
    }

    /** Phá lần lượt các khối đã đặt, từ cao xuống thấp. Trả về false khi đã dọn xong. */
    private boolean dismantle() {
        ServerLevel level = bot.level();
        scaffold.removeIf(p -> level.hasChunkAt(p)
                && (level.getBlockState(p).isAir() || !level.getBlockState(p).getFluidState().isEmpty()));
        BlockPos feet = Pathfinder.feet(bot), top = null;
        for (BlockPos p : scaffold) {
            if (stuck.contains(p) || !level.hasChunkAt(p)) continue;
            if (top == null || p.getY() > top.getY()
                    || p.getY() == top.getY() && p.distSqr(feet) < top.distSqr(feet)) top = p;
        }
        if (top == null) return false;
        boolean under = top.equals(feet.below());
        if (under || path.isEmpty() && Pathfinder.inReach(feet, top)) {
            if (under && !safeBelow(level, top) || !Tools.equip(bot, level.getBlockState(top))) {
                stuck.add(top);
                return true;
            }
            path.clear();
            if (mine(top)) {
                scaffold.remove(top);
                placed.remove(top);
                if (under) { // tụt xuống đúng chỗ khối vừa phá
                    Vec3 down = Vec3.atBottomCenterOf(top);
                    bot.setPos(down.x, down.y, down.z);
                }
            }
            return true;
        }
        if (path.isEmpty() && !plan(level, top)) {
            stuck.add(top);
            return true;
        }
        walk();
        return true;
    }

    // ---------- Nông Dân ----------

    private static boolean soil(BlockState s) {
        return s.is(Blocks.FARMLAND) || s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK);
    }

    private static boolean isSeed(ItemStack s) {
        return !s.isEmpty() && Block.byItem(s.getItem()) instanceof CropBlock;
    }

    // Đất được tưới khi có nước cách tối đa 4 ô ngang, cùng tầng hoặc cao hơn 1 tầng
    private boolean hasWater(ServerLevel level, BlockPos p) {
        for (BlockPos q : BlockPos.betweenClosed(p.offset(-4, 0, -4), p.offset(4, 1, 4))) {
            if (level.getFluidState(q).isEmpty()) continue;
            if (level.getBlockState(q).is(Blocks.WATER)) return true;
        }
        return false;
    }

    private static boolean open(ServerLevel level, BlockPos p) { // trống hoặc chỉ có cỏ dại
        BlockState st = level.getBlockState(p);
        return st.isAir() || st.canBeReplaced() && st.getFluidState().isEmpty();
    }

    /** 0 thu hoạch, 1 gieo hạt, 2 cuốc đất, -1 không có việc. p là ô đất. */
    private int farmTask(ServerLevel level, BlockPos p, boolean seeds) {
        BlockState state = level.getBlockState(p);
        if (!soil(state)) return -1;
        BlockState above = level.getBlockState(p.above());
        if (above.getBlock() instanceof CropBlock crop) return crop.isMaxAge(above) ? 0 : -1;
        if (state.is(Blocks.FARMLAND)) return seeds && above.isAir() ? 1 : -1;
        return open(level, p.above()) && hasWater(level, p) ? 2 : -1;
    }

    private void tickFarm() {
        ServerLevel level = bot.level();
        if (area == null || area.level() != level) { finish("Nông Dân cần khu vực trong thế giới này"); return; }
        if (idleWait > 0) { idleWait--; return; }
        if (farmTarget == null || bot.tickCount % 20 == 0) { // không cần lục kho mỗi tick
            hasSeeds = Tools.count(bot, Brain::isSeed) > 0 || Storage.ALL.stream().anyMatch(e -> isSeed(e.item));
        }
        boolean seeds = hasSeeds;
        if (farmTarget == null) { survey(level, seeds); return; }
        int task = farmTask(level, farmTarget, seeds);
        if (task < 0) { farmTarget = null; path.clear(); return; }
        if (!Pathfinder.goal(bot, Pathfinder.feet(bot), farmTarget, 4.5) || !path.isEmpty()) {
            if (path.isEmpty() && !plan(level, farmTarget)) {
                unreachable.add(farmTarget);
                farmTarget = null;
                pause = 20;
                return;
            }
            walk();
            return;
        }
        aim(Vec3.atCenterOf(farmTarget));
        if (!aligned()) return;
        doFarm(level, farmTarget, task);
        farmTarget = null;
        pause = 4;
    }

    /** Xem lại cả khu ruộng: việc cần làm, và bao lâu nữa kiểm tra tiếp. */
    private void survey(ServerLevel level, boolean seeds) {
        List<BlockPos> soils = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(area.min().below(), area.max())) {
            if (!level.hasChunkAt(p)) continue;
            BlockState state = level.getBlockState(p);
            if (soil(state)) soils.add(p.immutable());
        }
        int bestTask = 9;
        double bestDist = Double.MAX_VALUE;
        float ripest = 0;
        boolean growing = false;
        for (BlockPos p : soils) {
            BlockState above = level.getBlockState(p.above());
            if (above.getBlock() instanceof CropBlock crop) {
                growing = true;
                ripest = Math.max(ripest, crop.getAge(above) / (float) crop.getMaxAge());
            }
            if (unreachable.contains(p)) continue;
            int task = farmTask(level, p, seeds);
            if (task < 0 || task > bestTask) continue;
            double floors = p.getY() + 1 - bot.blockPosition().getY();
            double dist = p.distSqr(bot.blockPosition()) + 100 * floors * floors; // ưu tiên tầng đang đứng
            if (task < bestTask || dist < bestDist) {
                farmTarget = p;
                bestTask = task;
                bestDist = dist;
            }
        }
        if (!seeds && !warnedSeeds) {
            warnedSeeds = true;
            BotMod.tell(bot, "thiếu hạt giống, hãy bỏ hạt lúa, cà rốt, khoai tây hoặc củ dền vào kho");
        }
        if (farmTarget != null) { job = "Nông Dân: đang làm ruộng"; return; }
        // cây càng gần chín thì kiểm tra càng sớm: từ 30 giây đến 5 phút
        // chưa có cây nào (chờ nước, hạt): xem lại sau 10 giây
        idleWait = growing ? Math.max(600, Math.min(6000, (int) ((1 - ripest) * 6000))) : 200;
        job = "Nông Dân: kiểm tra lại sau " + idleWait / 20 + " giây";
        unreachable.clear();
    }

    private void doFarm(ServerLevel level, BlockPos p, int task) {
        if (task == 0) { // thu hoạch, nhớ loại cây để trồng lại
            Block crop = level.getBlockState(p.above()).getBlock();
            swing();
            if (bot.gameMode.destroyBlock(p.above())) {
                lastCrop.put(p, crop);
                drops.put(p.above(), 12);
            }
        } else if (task == 1) {
            Block old = lastCrop.get(p);
            Predicate<ItemStack> same = s -> isSeed(s) && Block.byItem(s.getItem()) == old;
            if (old != null && Tools.count(bot, same) == 0) Storage.fetch(bot, same, 16);
            Predicate<ItemStack> pick = old != null && Tools.count(bot, same) > 0 ? same : Brain::isSeed;
            if (Tools.count(bot, pick) == 0) Storage.fetch(bot, Brain::isSeed, 16);
            var items = bot.getInventory().getNonEquipmentItems();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).isEmpty() || !pick.test(items.get(i))) continue;
                Tools.hold(bot, i);
                ItemStack held = bot.getMainHandItem();
                level.setBlockAndUpdate(p.above(), Block.byItem(held.getItem()).defaultBlockState());
                held.shrink(1);
                swing();
                break;
            }
        } else if (task == 2) {
            if (!Tools.equipHoe(bot)) { finish("không có cuốc và không đủ nguyên liệu để chế"); return; }
            if (!level.getBlockState(p.above()).isAir()) level.destroyBlock(p.above(), true);
            level.setBlockAndUpdate(p, Blocks.FARMLAND.defaultBlockState());
            bot.getMainHandItem().hurtAndBreak(1, bot, EquipmentSlot.MAINHAND);
            swing();
        }
    }

    private boolean eating() {
        return bot.isUsingItem() && bot.getUsedItemHand() == InteractionHand.MAIN_HAND;
    }

    private boolean eat(Predicate<ItemStack> match) {
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isEmpty() && match.test(items.get(i))) {
                lowerShield();
                Tools.hold(bot, i);
                bot.startUsingItem(InteractionHand.MAIN_HAND); // ăn có hoạt ảnh
                return true;
            }
        }
        return false;
    }

    // ---------- Khiên ----------

    private boolean blocking() {
        return bot.isUsingItem() && bot.getUsedItemHand() == InteractionHand.OFF_HAND;
    }

    private void equipShield() {
        if (!autoArmor || !bot.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty()) return;
        if (Tools.count(bot, f -> f.is(Items.SHIELD)) == 0) {
            Storage.fetch(bot, f -> f.is(Items.SHIELD) && Tools.healthy(f), 1);
        }
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).is(Items.SHIELD)) {
                bot.setItemSlot(EquipmentSlot.OFFHAND, items.get(i));
                items.set(i, ItemStack.EMPTY);
                return;
            }
        }
    }

    private void raiseShield() {
        if (!bot.isUsingItem() && bot.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)) {
            bot.startUsingItem(InteractionHand.OFF_HAND);
        }
    }

    private void lowerShield() {
        if (blocking()) bot.stopUsingItem();
    }
}
