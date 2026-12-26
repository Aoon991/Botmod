package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Các kho có tên, độc lập với bot. Một kho dùng cho nhiều bot, một bot dùng nhiều kho. */
public final class Storage {
    public record Depot(ServerLevel level, List<BlockPos> chests) {}
    public static final Map<String, Depot> ALL = new LinkedHashMap<>();

    public static boolean isDouble(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.getBlock() instanceof ChestBlock && s.getValue(ChestBlock.TYPE) != ChestType.SINGLE;
    }

    /** Thêm rương/thùng; rương đôi chỉ tính một lần. */
    public static boolean add(Depot depot, BlockPos p) {
        ServerLevel level = depot.level();
        var entity = level.getBlockEntity(p);
        if (!(entity instanceof ChestBlockEntity || entity instanceof BarrelBlockEntity)) return false;
        if (depot.chests().contains(p)) return false;
        if (isDouble(level, p)
                && depot.chests().contains(p.relative(ChestBlock.getConnectedDirection(level.getBlockState(p))))) {
            return false;
        }
        depot.chests().add(p.immutable());
        return true;
    }

    public static String label(ServerLevel level, BlockPos p) {
        var entity = level.getBlockEntity(p);
        String kind = isDouble(level, p) ? "Rương đôi" : entity instanceof BarrelBlockEntity ? "Thùng"
                : entity instanceof ChestBlockEntity ? "Rương" : "Đã mất";
        return kind + " (" + p.toShortString() + ")";
    }

    public static Depot create(ServerLevel level) { return new Depot(level, new ArrayList<>()); }
}
