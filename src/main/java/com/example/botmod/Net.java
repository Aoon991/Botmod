package com.example.botmod;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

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

    public record Info(String name, String job, int hp, int food, String pos, String area, int chests, boolean replant, List<String> items) {}
    public record Snapshot(String message, List<Info> bots) {}
}
