package com.example.botmod;

import com.example.botmod.mixin.ConnectionAccessor;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/** Kết nối giả: bot không có máy khách nên mọi gói tin gửi đi đều bị bỏ qua. */
public class FakeConnection extends Connection {
    public FakeConnection() {
        super(PacketFlow.SERVERBOUND);
        ((ConnectionAccessor) this).botmod$setChannel(new EmbeddedChannel());
    }
    @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
    @Override public void setReadOnly() {}
    @Override public void handleDisconnection() {}
    @Override public void setListenerForServerboundHandshake(PacketListener listener) {}
    @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}
}
