package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/** Tìm đường A*: đi bộ, lên/xuống bậc, đào xuyên qua khối tự nhiên. */
public final class Pathfinder {
    /** clear = các ô phải trống trước khi bước tới pos. */
    public record Step(BlockPos pos, List<BlockPos> clear) {}
    private record Node(BlockPos pos, Node parent, List<BlockPos> clear, double g, double f) {}

    public static boolean passable(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return (s.getCollisionShape(level, p).isEmpty() || openable(s) || s.getBlock() instanceof LadderBlock)
                && level.getFluidState(p).isEmpty();
    }

    /** Cửa gỗ, cổng rào: bot tự mở được. */
    public static boolean openable(BlockState s) {
        return s.getBlock() instanceof FenceGateBlock || s.getBlock() instanceof DoorBlock && !s.is(Blocks.IRON_DOOR);
    }

    /** Ô bot đang đứng; trên đất cuốc hay phiến đá thì tính là ô phía trên. */
    public static BlockPos feet(BotPlayer bot) {
        BlockPos p = bot.blockPosition();
        return passable(bot.level(), p) ? p : p.above();
    }

    /** Đã đứng đủ gần chưa. Nông Dân phải ở đúng tầng, không với xuyên sàn. */
    public static boolean goal(BotPlayer bot, BlockPos feet, BlockPos target, double reach) {
        return inReach(feet, target, reach)
                && (!bot.brain.farming() || Math.abs(feet.getY() - target.getY() - 1) <= 1);
    }

    /** Chỉ đào khối tự nhiên, trong khu vực, và khi xử lý được chất lỏng xung quanh. */
    public static boolean diggable(BotPlayer bot, BlockPos p) {
        ServerLevel level = bot.level();
        if (bot.brain.farming()) return false; // nông dân không đào phá ruộng
        Area area = bot.brain.area;
        if (area == null || bot.brain.cannotDig.contains(p) || !area.contains(level, p) || !level.getFluidState(p).isEmpty()) return false;
        BlockState s = level.getBlockState(p);
        boolean natural = s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.BASE_STONE_NETHER)
                || s.is(BlockTags.DIRT) || s.is(Blocks.GRASS_BLOCK) || s.is(BlockTags.SAND)
                || s.is(BlockTags.LEAVES) || s.is(Blocks.GRAVEL) || s.is(Blocks.SANDSTONE) || Brain.isOre(s);
        return (natural || bot.brain.placed.contains(p) || bot.brain.sealed.contains(p) || bot.brain.mayClear(s)) && Safety.canSecure(bot, p);
    }

    public static boolean inReach(BlockPos feet, BlockPos target) { return inReach(feet, target, 4.5); }

    public static boolean inReach(BlockPos feet, BlockPos target, double reach) {
        return Vec3.atBottomCenterOf(feet).add(0, 1.62, 0).distanceTo(Vec3.atCenterOf(target)) <= reach;
    }

    public static List<Step> find(BotPlayer bot, BlockPos target) { return find(bot, target, 4.5); }

    public static List<Step> find(BotPlayer bot, BlockPos target, double reach) {
        List<Step> way = search(bot, target, reach, false); // ưu tiên đường có sẵn
        if (way != null || bot.brain.farming() || bot.brain.dismantling() || Safety.blocks(bot) == 0) return way;
        return search(bot, target, reach, true);             // hết cách mới đặt khối
    }

    private static List<Step> search(BotPlayer bot, BlockPos target, double reach, boolean place) {
        ServerLevel level = bot.level();
        BlockPos start = feet(bot);
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Set<BlockPos> closed = new HashSet<>();
        open.add(new Node(start, null, List.of(), 0, 0));
        while (!open.isEmpty() && closed.size() < (bot.brain.farming() ? 80000 : 20000)) {
            Node n = open.poll();
            if (!closed.add(n.pos())) continue;
            if (goal(bot, n.pos(), target, reach)) {
                LinkedList<Step> path = new LinkedList<>();
                for (Node c = n; c.parent() != null; c = c.parent()) path.addFirst(new Step(c.pos(), c.clear()));
                return path;
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos side = n.pos().relative(d);
                add(bot, open, n, side, List.of(side.above(), side), target, place);
                var step = level.getBlockState(side).getBlock();
                List<BlockPos> up = step instanceof StairBlock || step instanceof SlabBlock // cầu thang: trần thấp vẫn lên được
                        ? List.of(side.above(2), side.above()) : List.of(n.pos().above(2), side.above(2), side.above());
                add(bot, open, n, side.above(), up, target, place);
                add(bot, open, n, side.below(), List.of(side.above(), side, side.below()), target, place);
            }
            add(bot, open, n, n.pos().below(), List.of(n.pos().below()), target, place);
            if (level.getBlockState(n.pos()).getBlock() instanceof LadderBlock) { // leo thang
                add(bot, open, n, n.pos().above(), List.of(n.pos().above()), target, place);
            }
            if (place) { // xây cột đi thẳng lên
                add(bot, open, n, n.pos().above(), List.of(n.pos().above(2), n.pos().above()), target, true);
            }
        }
        return null;
    }

    private static void add(BotPlayer bot, PriorityQueue<Node> open, Node from, BlockPos to,
                            List<BlockPos> cells, BlockPos target, boolean place) {
        ServerLevel level = bot.level();
        if (!level.hasChunkAt(to) || to.getY() <= level.getMinY()) return;
        double cost = 1;
        BlockPos floor = to.below();
        if (openable(level.getBlockState(floor))) return; // không trèo lên đầu cánh cửa
        if (level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) {
            // thiếu chỗ đứng: bắc khối nếu được
            if (!place || bot.brain.area == null || !bot.brain.area.contains(level, floor)
                    || !level.getBlockState(floor).canBeReplaced() || Safety.blocks(bot) == 0) return;
            cost += 3;
        }
        for (BlockPos c : cells) {
            if (passable(level, c)) continue;
            if (!diggable(bot, c)) return;
            cost += 4;
        }
        double g = from.g() + cost;
        open.add(new Node(to, from, cells, g, g + Math.sqrt(to.distSqr(target))));
    }
}
