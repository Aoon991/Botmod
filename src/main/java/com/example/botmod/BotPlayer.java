package com.example.botmod;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Bot là một người chơi thật đối với server: tải chunk, làm quái xuất hiện, có túi đồ. */
public class BotPlayer extends ServerPlayer {
    public final Brain brain;

    public BotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
        super(server, level, profile, ClientInformation.createDefault());
        this.brain = new Brain(this);
    }

    @Override
    public void tick() {
        if (level().getServer().getTickCount() % 10 == 0 && connection != null) {
            connection.resetPosition();
            level().getChunkSource().move(this);
        }
        super.tick();
        doTick(); // người chơi thật được gọi qua gói tin; bot phải tự gọi
    }
}
