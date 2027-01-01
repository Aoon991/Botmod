package com.example.botmod;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

/** Bot là một người chơi thật đối với server: tải chunk, làm quái xuất hiện, có túi đồ. */
public class BotPlayer extends ServerPlayer {
    public final Brain brain;

    public BotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
        super(server, level, profile, ClientInformation.createDefault());
        this.brain = new Brain(this);
    }

    /** Chết thì đồ trên người vào kho chung, không văng ra ngoài. */
    @Override
    public void die(DamageSource source) {
        if (Storage.ready) {
            Storage.collectXp(this);
            for (ItemStack stack : getInventory().getNonEquipmentItems()) Storage.add(stack);
            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                    EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
                Storage.add(getItemBySlot(slot).copy());
                setItemSlot(slot, ItemStack.EMPTY);
            }
        }
        super.die(source);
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
