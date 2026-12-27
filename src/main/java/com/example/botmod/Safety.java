package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

/** Đặt khối để bịt nước, dung nham và bắc cầu qua khoảng trống. */
public final class Safety {
    public static boolean isBuilding(ItemStack s) {
        return s.is(ItemTags.STONE_TOOL_MATERIALS) || s.is(Items.DIRT)
                || s.is(Items.NETHERRACK) || s.is(Items.STONE) || s.is(Items.ANDESITE) || s.is(Items.GRANITE)
                || s.is(Items.DIORITE) || s.is(Items.TUFF) || s.is(Items.DEEPSLATE) || s.is(Items.SANDSTONE)
                || s.is(Items.BASALT) || s.is(Items.END_STONE) || s.is(Items.COARSE_DIRT);
    }

    /** Số khối trong túi; sắp hết thì lấy ngay từ kho chung. */
    public static int blocks(BotPlayer bot) {
        int have = Tools.count(bot, Safety::isBuilding);
        if (have < 4 && bot.brain.lastRestock != bot.tickCount) { // tối đa 1 lần mỗi tick
            bot.brain.lastRestock = bot.tickCount;
            Storage.fetch(bot, Safety::isBuilding, 64 - have);
            have = Tools.count(bot, Safety::isBuilding);
        }
        return have;
    }

    private static boolean put(BotPlayer bot, BlockPos pos) {
        ServerLevel level = bot.level();
        if (!level.getBlockState(pos).canBeReplaced()) return false;
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (s.isEmpty() || !isBuilding(s)) continue;
            level.setBlockAndUpdate(pos.immutable(), Block.byItem(s.getItem()).defaultBlockState());
            s.shrink(1);
            bot.brain.swing();
            return true;
        }
        return false;
    }

    /** Đặt khối để bắc cầu, leo lên: chỉ trong khu vực. */
    public static boolean place(BotPlayer bot, BlockPos pos) {
        Area area = bot.brain.area;
        if (area == null || !area.contains(bot.level(), pos) || !put(bot, pos)) return false;
        bot.brain.placed.add(pos.immutable());
        return true;
    }

    /** Ô nằm trong khu vực hoặc sát mép khu vực. */
    private static boolean near(Area area, ServerLevel level, BlockPos p) {
        if (area == null || area.level() != level) return false;
        return p.getX() >= area.min().getX() - 1 && p.getX() <= area.max().getX() + 1
                && p.getY() >= area.min().getY() - 1 && p.getY() <= area.max().getY() + 1
                && p.getZ() >= area.min().getZ() - 1 && p.getZ() <= area.max().getZ() + 1;
    }

    /** Lấp nước hoặc dung nham. Khối lấp nằm trong khu khai thác sẽ được đào sau. */
    public static boolean seal(BotPlayer bot, BlockPos pos) {
        Area area = bot.brain.area;
        if (!near(area, bot.level(), pos) || !put(bot, pos)) return false;
        if (bot.brain.mining() && area.contains(bot.level(), pos)) {
            bot.brain.sealed.add(pos.immutable());
            bot.brain.placed.remove(pos);
        } else bot.brain.placed.add(pos.immutable());
        return true;
    }

    /** Kiểm tra (không đặt gì): mọi nước, dung nham quanh ô này có lấp được không. */
    public static boolean canSecure(BotPlayer bot, BlockPos pos) {
        ServerLevel level = bot.level();
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            if (level.getFluidState(n).isEmpty()) continue;
            if (!near(bot.brain.area, level, n) || !level.getBlockState(n).canBeReplaced()) return false;
            if (blocks(bot) == 0) {
                bot.brain.warnNoBlocks();
                return false;
            }
        }
        return true;
    }

    /** Lấp chất lỏng quanh ô sắp đào. */
    public static boolean secure(BotPlayer bot, BlockPos pos) {
        if (!canSecure(bot, pos)) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            if (!bot.level().getFluidState(n).isEmpty() && !seal(bot, n)) return false;
        }
        return true;
    }
}
