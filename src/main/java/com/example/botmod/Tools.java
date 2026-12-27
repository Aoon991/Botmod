package com.example.botmod;

import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.function.Predicate;

/** Chọn công cụ, thay khi độ bền dưới 10, và tự chế tạo cái mới. */
public final class Tools {
    public static final int MIN_DURABILITY = 10;

    private record Tier(Predicate<ItemStack> material, Item pickaxe, Item axe, Item shovel) {}
    private static final List<Tier> TIERS = List.of(
            new Tier(s -> s.is(Items.DIAMOND), Items.DIAMOND_PICKAXE, Items.DIAMOND_AXE, Items.DIAMOND_SHOVEL),
            new Tier(s -> s.is(Items.IRON_INGOT), Items.IRON_PICKAXE, Items.IRON_AXE, Items.IRON_SHOVEL),
            new Tier(s -> s.is(ItemTags.STONE_TOOL_MATERIALS), Items.STONE_PICKAXE, Items.STONE_AXE, Items.STONE_SHOVEL),
            new Tier(s -> s.is(ItemTags.PLANKS), Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_SHOVEL));

    static boolean healthy(ItemStack s) {
        return !s.isDamageableItem() || s.getMaxDamage() - s.getDamageValue() >= MIN_DURABILITY;
    }

    private static boolean works(ItemStack tool, BlockState state) {
        return !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
    }

    /** Cầm công cụ phù hợp. Trả về false nếu khối cần công cụ mà bot không có và không chế được. */
    public static boolean equip(BotPlayer bot, BlockState state) {
        TagKey<Item> kind = state.is(BlockTags.MINEABLE_WITH_PICKAXE) ? ItemTags.PICKAXES
                : state.is(BlockTags.MINEABLE_WITH_AXE) ? ItemTags.AXES
                : state.is(BlockTags.MINEABLE_WITH_SHOVEL) ? ItemTags.SHOVELS : null;
        if (kind != null) {
            int best = find(bot, kind, state);
            boolean search = bot.tickCount >= bot.brain.noToolUntil.getOrDefault(kind, 0);
            if (best < 0 && search && Storage.fetch(bot, s -> s.is(kind) && healthy(s) && works(s, state), 1)) {
                best = find(bot, kind, state);
            }
            if (best < 0 && search && craft(bot, kind, state)) best = find(bot, kind, state);
            if (best >= 0) { hold(bot, best); return true; }
            if (search) bot.brain.noToolUntil.put(kind, bot.tickCount + 100);
        }
        // Không có công cụ tốt: dùng tay, cất công cụ sắp hỏng đi
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isDamageableItem()) { hold(bot, i); break; }
        }
        return works(bot.getMainHandItem(), state);
    }

    private static int find(BotPlayer bot, TagKey<Item> kind, BlockState state) {
        var items = bot.getInventory().getNonEquipmentItems();
        int best = -1;
        float speed = 0;
        for (int i = 0; i < items.size(); i++) {
            ItemStack s = items.get(i);
            if (s.is(kind) && healthy(s) && works(s, state) && s.getDestroySpeed(state) > speed) {
                speed = s.getDestroySpeed(state);
                best = i;
            }
        }
        return best;
    }

    static void hold(BotPlayer bot, int slot) {
        Inventory inv = bot.getInventory();
        ItemStack first = inv.getNonEquipmentItems().get(0);
        inv.getNonEquipmentItems().set(0, inv.getNonEquipmentItems().get(slot));
        inv.getNonEquipmentItems().set(slot, first);
        inv.setSelectedSlot(0);
    }

    static int count(BotPlayer bot, Predicate<ItemStack> match) {
        return bot.getInventory().getNonEquipmentItems().stream().filter(match).mapToInt(ItemStack::getCount).sum();
    }

    private static void take(BotPlayer bot, Predicate<ItemStack> match, int amount) {
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (amount <= 0) return;
            if (!s.isEmpty() && match.test(s)) {
                int n = Math.min(amount, s.getCount());
                s.shrink(n);
                amount -= n;
            }
        }
    }

    private static void give(BotPlayer bot, ItemStack stack) {
        if (!bot.getInventory().add(stack)) { // túi đầy: thả xuống chân
            bot.level().addFreshEntity(new net.minecraft.world.entity.item.ItemEntity(
                    bot.level(), bot.getX(), bot.getY(), bot.getZ(), stack));
        }
    }

    /** Đổi 1 khúc gỗ thành 4 ván (gỗ sồi). */
    private static boolean logToPlanks(BotPlayer bot) {
        need(bot, s -> s.is(ItemTags.LOGS), 1);
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (!s.is(ItemTags.LOGS)) continue;
            s.shrink(1);
            give(bot, new ItemStack(Items.OAK_PLANKS, 4));
            return true;
        }
        return false;
    }

    private static void need(BotPlayer bot, Predicate<ItemStack> match, int amount) {
        Storage.fetch(bot, match, amount - count(bot, match));
    }

    private static boolean ensurePlanks(BotPlayer bot, int need) {
        need(bot, s -> s.is(ItemTags.PLANKS), need);
        while (count(bot, s -> s.is(ItemTags.PLANKS)) < need) {
            if (!logToPlanks(bot)) return false;
        }
        return true;
    }

    /** Cần câu: 3 gậy + 2 dây. */
    static boolean craftRod(BotPlayer bot) {
        need(bot, s -> s.is(Items.STRING), 2);
        if (count(bot, s -> s.is(Items.STRING)) < 2) return false;
        need(bot, s -> s.is(Items.STICK), 3);
        need(bot, s -> s.is(Items.CRAFTING_TABLE), 1);
        if (count(bot, s -> s.is(Items.CRAFTING_TABLE)) == 0) {
            if (!ensurePlanks(bot, 4)) return false;
            take(bot, s -> s.is(ItemTags.PLANKS), 4);
            give(bot, new ItemStack(Items.CRAFTING_TABLE));
        }
        while (count(bot, s -> s.is(Items.STICK)) < 3) {
            if (!ensurePlanks(bot, 2)) return false;
            take(bot, s -> s.is(ItemTags.PLANKS), 2);
            give(bot, new ItemStack(Items.STICK, 4));
        }
        take(bot, s -> s.is(Items.STICK), 3);
        take(bot, s -> s.is(Items.STRING), 2);
        give(bot, new ItemStack(Items.FISHING_ROD));
        BotMod.tell(bot, "đã chế tạo cần câu");
        return true;
    }

    /** Chế đuốc: 1 than + 1 gậy = 4 đuốc. */
    static void craftTorches(BotPlayer bot) {
        need(bot, s -> s.is(ItemTags.COALS), 4);
        int coal = Math.min(4, count(bot, s -> s.is(ItemTags.COALS)));
        if (coal == 0) return;
        need(bot, s -> s.is(Items.STICK), coal);
        if (count(bot, s -> s.is(Items.STICK)) < coal && ensurePlanks(bot, 2)) {
            take(bot, s -> s.is(ItemTags.PLANKS), 2);
            give(bot, new ItemStack(Items.STICK, 4));
        }
        int n = Math.min(coal, count(bot, s -> s.is(Items.STICK)));
        if (n == 0) return;
        take(bot, s -> s.is(ItemTags.COALS), n);
        take(bot, s -> s.is(Items.STICK), n);
        give(bot, new ItemStack(Items.TORCH, n * 4));
    }

    /** Cầm cuốc: lấy trong túi, trong kho, hoặc tự chế (2 vật liệu + 2 gậy). */
    static boolean equipHoe(BotPlayer bot) {
        Predicate<ItemStack> good = s -> s.is(ItemTags.HOES) && healthy(s);
        if (count(bot, good) == 0 && !Storage.fetch(bot, good, 1)) {
            need(bot, s -> s.is(Items.STICK), 2);
            if (count(bot, s -> s.is(Items.STICK)) < 2) {
                if (!ensurePlanks(bot, 2)) return false;
                take(bot, s -> s.is(ItemTags.PLANKS), 2);
                give(bot, new ItemStack(Items.STICK, 4));
            }
            need(bot, s -> s.is(Items.IRON_INGOT), 2);
            if (count(bot, s -> s.is(Items.IRON_INGOT)) >= 2) {
                take(bot, s -> s.is(Items.IRON_INGOT), 2);
                give(bot, new ItemStack(Items.IRON_HOE));
            } else {
                need(bot, s -> s.is(ItemTags.STONE_TOOL_MATERIALS), 2);
                if (count(bot, s -> s.is(ItemTags.STONE_TOOL_MATERIALS)) >= 2) {
                    take(bot, s -> s.is(ItemTags.STONE_TOOL_MATERIALS), 2);
                    give(bot, new ItemStack(Items.STONE_HOE));
                } else {
                    if (!ensurePlanks(bot, 2)) return false;
                    take(bot, s -> s.is(ItemTags.PLANKS), 2);
                    give(bot, new ItemStack(Items.WOODEN_HOE));
                }
            }
        }
        var items = bot.getInventory().getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            if (good.test(items.get(i))) { hold(bot, i); return true; }
        }
        return false;
    }

    private static boolean craft(BotPlayer bot, TagKey<Item> kind, BlockState state) {
        int heads = kind == ItemTags.SHOVELS ? 1 : 3;
        // Bàn chế tạo: chế một lần rồi bot mang theo
        need(bot, s -> s.is(Items.CRAFTING_TABLE), 1);
        need(bot, s -> s.is(Items.STICK), 2);
        if (count(bot, s -> s.is(Items.CRAFTING_TABLE)) == 0) {
            if (!ensurePlanks(bot, 4)) return false;
            take(bot, s -> s.is(ItemTags.PLANKS), 4);
            give(bot, new ItemStack(Items.CRAFTING_TABLE));
        }
        if (count(bot, s -> s.is(Items.STICK)) < 2) {
            if (!ensurePlanks(bot, 2)) return false;
            take(bot, s -> s.is(ItemTags.PLANKS), 2);
            give(bot, new ItemStack(Items.STICK, 4));
        }
        for (Tier t : TIERS) {
            Item result = kind == ItemTags.PICKAXES ? t.pickaxe() : kind == ItemTags.AXES ? t.axe() : t.shovel();
            if (!works(new ItemStack(result), state)) continue;
            boolean wood = t.pickaxe() == Items.WOODEN_PICKAXE;
            // kim cương trong kho chung không tự đem chế
            if (!wood && t.pickaxe() != Items.DIAMOND_PICKAXE) need(bot, t.material(), heads);
            if (wood ? !ensurePlanks(bot, heads) : count(bot, t.material()) < heads) continue;
            take(bot, t.material(), heads);
            take(bot, s -> s.is(Items.STICK), 2);
            give(bot, new ItemStack(result));
            BotMod.tell(bot, "đã chế tạo " + new ItemStack(result).getHoverName().getString());
            return true;
        }
        return false;
    }
}
