package com.example.botmod;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/** Khu vực khai thác: bot chỉ được phá và đặt khối bên trong hộp này. */
public record Area(ServerLevel level, BlockPos min, BlockPos max) {
    public boolean contains(ServerLevel l, BlockPos p) {
        return l == level
                && p.getX() >= min.getX() && p.getX() <= max.getX()
                && p.getY() >= min.getY() && p.getY() <= max.getY()
                && p.getZ() >= min.getZ() && p.getZ() <= max.getZ();
    }
}
