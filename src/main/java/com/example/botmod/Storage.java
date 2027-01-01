package com.example.botmod;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.Predicate;

/** Kho chung vô hạn cho người chơi và bot. */
public final class Storage {
    public static final class Entry {
        public final long id;
        public final ItemStack item; // mẫu, số lượng luôn là 1
        public long count;
        Entry(long id, ItemStack item, long count) { this.id = id; this.item = item; this.count = count; }
    }

    public static final List<Entry> ALL = new ArrayList<>();
    public static final Set<String> NO_PICKUP = new HashSet<>(); // người chơi đã tắt tự hút
    private static final List<Memory.SavedItem> UNREADABLE = new ArrayList<>(); // giữ lại để không mất đồ
    private static long nextId = 1;
    public static boolean ready = false; // chỉ nhận đồ khi đã đọc file xong

    // ---------- EXP chung ----------
    public static long xp = 0;

    /** Tổng điểm kinh nghiệm để đạt một cấp (công thức của game). */
    public static int pointsFor(int level) {
        if (level <= 16) return level * level + 6 * level;
        if (level <= 31) return (int) (2.5 * level * level - 40.5 * level + 360);
        return (int) (4.5 * level * level - 162.5 * level + 2220);
    }

    public static int points(Player p) {
        return pointsFor(p.experienceLevel) + Math.round(p.experienceProgress * p.getXpNeededForNextLevel());
    }

    /** Chuyển toàn bộ EXP của bot vào kho chung. */
    public static void collectXp(ServerPlayer bot) {
        if (!ready) return;
        int points = points(bot);
        if (points <= 0) return;
        xp += points;
        bot.setExperienceLevels(0);
        bot.setExperiencePoints(0);
    }

    public static void add(ItemStack stack) { add(stack, stack.getCount()); stack.setCount(0); }

    private static void add(ItemStack stack, long amount) {
        if (stack.isEmpty() || amount <= 0) return;
        for (Entry e : ALL) {
            if (ItemStack.isSameItemSameComponents(e.item, stack)) { e.count += amount; return; }
        }
        ALL.add(new Entry(nextId++, stack.copyWithCount(1), amount));
    }

    private static int move(Entry e, int amount, Inventory to) {
        int moved = 0;
        while (moved < amount && e.count > 0) {
            int n = (int) Math.min(Math.min(amount - moved, e.count), e.item.getMaxStackSize());
            ItemStack part = e.item.copyWithCount(n);
            to.add(part);
            int done = n - part.getCount();
            if (done <= 0) break;
            moved += done;
            e.count -= done;
        }
        if (e.count <= 0) ALL.remove(e);
        return moved;
    }

    /** Đồ không xếp chồng cùng tên được gộp một dòng (sách phù phép để riêng). */
    public static String groupKey(Entry e) {
        if (e.item.getMaxStackSize() > 1 || e.item.is(Items.ENCHANTED_BOOK)) return "#" + e.id;
        return BuiltInRegistries.ITEM.getKey(e.item.getItem()) + "|" + e.item.getHoverName().getString();
    }

    /** Thứ tự lấy ra: đồ phù phép trước, rồi đồ còn bền nhất. */
    public static final Comparator<Entry> BEST_FIRST = Comparator
            .comparing((Entry e) -> !e.item.isEnchanted())
            .thenComparingInt(e -> e.item.getDamageValue());

    public static int take(long id, int amount, Inventory to) {
        for (Entry first : ALL) {
            if (first.id != id) continue;
            String key = groupKey(first);
            int moved = 0;
            for (Entry e : ALL.stream().filter(x -> groupKey(x).equals(key)).sorted(BEST_FIRST).toList()) {
                if (moved >= amount) break;
                moved += move(e, amount - moved, to);
            }
            return moved;
        }
        return 0;
    }

    /** Bot lấy đồ từ kho. Không đụng tới đồ đã phù phép. */
    public static boolean fetch(BotPlayer bot, Predicate<ItemStack> match, int amount) {
        if (!ready || amount <= 0) return false;
        int got = 0;
        for (Entry e : new ArrayList<>(ALL)) {
            if (got >= amount) break;
            if (!e.item.isEnchanted() && match.test(e.item)) got += move(e, amount - got, bot.getInventory());
        }
        return got > 0;
    }

    /** Đồ vừa nhặt đi thẳng vào kho. Trả về true nếu đã hút. */
    public static boolean absorb(ItemEntity entity, Player player) {
        if (!ready || !(player instanceof ServerPlayer p) || entity.isRemoved() || entity.hasPickUpDelay()
                || p.isSpectator() || p.isCreative()) return false;
        if (!(p instanceof BotPlayer) && NO_PICKUP.contains(p.getStringUUID())) return false;
        ItemStack stack = entity.getItem();
        if (stack.isEmpty()) return false;
        p.take(entity, stack.getCount()); // hiệu ứng vật phẩm bay vào người
        add(stack.copy());
        entity.discard();
        return true;
    }

    static void save(MinecraftServer server, Memory.Saved saved) {
        var ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (Entry e : ALL) {
            Optional<JsonElement> json = ItemStack.CODEC.encodeStart(ops, e.item).result();
            if (json.isPresent()) saved.items.add(new Memory.SavedItem(json.get(), e.count));
            else LoggerFactory.getLogger("botmod").error("Không lưu được vật phẩm {}", e.item);
        }
        saved.items.addAll(UNREADABLE);
        saved.noPickup.addAll(NO_PICKUP);
        saved.xp = xp;
    }

    static void load(MinecraftServer server, Memory.Saved saved) {
        clear();
        var ops = server.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (Memory.SavedItem s : saved.items) {
            Optional<ItemStack> item = ItemStack.CODEC.parse(ops, s.stack).result();
            if (item.isPresent()) add(item.get(), s.count);
            else UNREADABLE.add(s);
        }
        NO_PICKUP.addAll(saved.noPickup);
        xp = saved.xp;
        ready = true;
    }

    static void clear() {
        ready = false;
        ALL.clear();
        UNREADABLE.clear();
        NO_PICKUP.clear();
        xp = 0;
    }
}
