package com.example.botmod;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Ghi nhớ bot và kho vào file botmod.json trong thư mục thế giới. */
public final class Memory {
    public static class Saved {
        public List<SavedBot> bots = new ArrayList<>();
        public List<SavedItem> items = new ArrayList<>();
        public List<String> noPickup = new ArrayList<>();
        public long xp;
    }
    public static class SavedItem {
        public JsonElement stack;
        public long count;
        public SavedItem(JsonElement stack, long count) { this.stack = stack; this.count = count; }
    }
    public static class SavedBot {
        public String name, dim, order, areaDim;
        public double x, y, z;
        public float yaw;
        public int remaining;
        public boolean replant, autoArmor = true;
        public int[] areaMin, areaMax, fishSpot;
        public List<int[]> placed = new ArrayList<>();
        public List<int[]> scaffold = new ArrayList<>();
        public List<int[]> sealed = new ArrayList<>();
    }

    public static int[] pack(BlockPos p) { return new int[]{p.getX(), p.getY(), p.getZ()}; }
    public static BlockPos unpack(int[] a) { return new BlockPos(a[0], a[1], a[2]); }
    public static String dim(ServerLevel level) { return level.dimension().toString(); }

    public static ServerLevel level(MinecraftServer server, String dim) {
        for (ServerLevel l : server.getAllLevels()) if (dim(l).equals(dim)) return l;
        return null;
    }

    private static Path file(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("botmod.json");
    }

    private static String last; // nội dung đã ghi, để không ghi lại khi không đổi

    public static void write(MinecraftServer server, Saved saved) {
        try {
            String json = new Gson().toJson(saved);
            String key = file(server) + json;
            if (key.equals(last) && Files.exists(file(server))) return;
            Path temp = file(server).resolveSibling("botmod.json.tmp");
            Files.writeString(temp, json);
            Files.move(temp, file(server), StandardCopyOption.REPLACE_EXISTING);
            last = key;
        } catch (Exception e) {
            LoggerFactory.getLogger("botmod").error("Không lưu được dữ liệu bot", e);
        }
    }

    public static Saved read(MinecraftServer server) {
        try {
            if (!Files.exists(file(server))) return new Saved();
            Saved saved = new Gson().fromJson(Files.readString(file(server)), Saved.class);
            return saved == null ? new Saved() : saved;
        } catch (Exception e) {
            LoggerFactory.getLogger("botmod").error("Không đọc được dữ liệu bot", e);
            return null; // giữ nguyên file, không ghi đè
        }
    }
}
