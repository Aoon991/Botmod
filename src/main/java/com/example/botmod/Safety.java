package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/** Đặt khối để bịt nước, dung nham và bắc cầu qua khoảng trống. */
public final class Safety {
    public static boolean isBuilding(ItemStack s) {
        return s.is(ItemTags.STONE_TOOL_MATERIALS) || s.is(Items.DIRT)
                || s.is(Items.NETHERRACK) || s.is(Items.STONE);
    }

    public static int blocks(BotPlayer bot) { return Tools.count(bot, Safety::isBuilding); }

    public static boolean place(BotPlayer bot, BlockPos pos) {
        ServerLevel level = bot.level();
        Area area = bot.brain.area;
        if (area == null || !area.contains(level, pos) || !level.getBlockState(pos).canBeReplaced()) return false;
        for (ItemStack s : bot.getInventory().getNonEquipmentItems()) {
            if (s.isEmpty() || !isBuilding(s)) continue;
            level.setBlockAndUpdate(pos.immutable(), Block.byItem(s.getItem()).defaultBlockState());
            s.shrink(1);
            bot.brain.swing();
            bot.brain.placed.add(pos.immutable());
            return true;
        }
        return false;
    }

    /** Kiểm tra (không đặt gì): đào ô này có xử lý được chất lỏng xung quanh không. */
    public static boolean canSecure(BotPlayer bot, BlockPos pos) {
        ServerLevel level = bot.level();
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            if (level.getFluidState(n).isEmpty()) continue;
            boolean canSeal = bot.brain.area.contains(level, n) && level.getBlockState(n).canBeReplaced()
                    && blocks(bot) > 0;
            // nước ngoài khu vực thì chấp nhận, dung nham thì không
            if (!canSeal && level.getBlockState(n).is(Blocks.LAVA)) return false;
        }
        return true;
    }

    /** Bịt chất lỏng quanh ô sắp đào. */
    public static boolean secure(BotPlayer bot, BlockPos pos) {
        if (!canSecure(bot, pos)) return false;
        for (Direction d : Direction.values()) {
            BlockPos n = pos.relative(d);
            if (!bot.level().getFluidState(n).isEmpty() && !place(bot, n)
                    && bot.level().getBlockState(n).is(Blocks.LAVA)) return false;
        }
        return true;
    }
}
