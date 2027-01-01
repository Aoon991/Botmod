package com.example.botmod;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/** Dữ liệu trao đổi giữa bảng điều khiển và server. */
public final class Net {
    public record Cmd(String line) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<Cmd> TYPE =
                new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("botmod", "cmd"));
        public static final StreamCodec<ByteBuf, Cmd> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, Cmd::line, Cmd::new);
        @Override public CustomPacketPayload.Type<Cmd> type() { return TYPE; }
    }

    public record State(String json) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<State> TYPE =
                new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("botmod", "state"));
        public static final StreamCodec<ByteBuf, State> CODEC =
                StreamCodec.composite(ByteBufCodecs.STRING_UTF8, State::json, State::new);
        @Override public CustomPacketPayload.Type<State> type() { return TYPE; }
    }

    public record Info(String name, String job, int hp, int food, String pos, String area, boolean replant, int armor, boolean autoArmor, int xp) {}
    public record Row(long id, long count) {}
    public record Page(List<Row> rows, int page, int pages, boolean autoPickup, long xp) {}
    public record Snapshot(String message, List<Info> bots, Page stock) {}

    public record Items(String key, List<ItemStack> stacks) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<Items> TYPE =
                new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath("botmod", "items"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Items> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, Items::key,
                ItemStack.OPTIONAL_STREAM_CODEC.apply(ByteBufCodecs.list()), Items::stacks, Items::new);
        @Override public CustomPacketPayload.Type<Items> type() { return TYPE; }
    }
}
