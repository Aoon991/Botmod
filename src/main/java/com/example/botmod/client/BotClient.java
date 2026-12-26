package com.example.botmod.client;

import com.example.botmod.Net;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public class BotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("botmod", "main"));
        // Phím mặc định G, đổi được trong Options > Controls
        KeyMapping open = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.botmod.panel", InputConstants.KEY_G, category));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (open.consumeClick()) {
                if (client.player != null) client.gui.setScreen(new BotScreen());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(Net.State.TYPE, (payload, context) -> BotScreen.receive(payload.json()));
        ClientPlayNetworking.registerGlobalReceiver(Net.Items.TYPE,
                (payload, context) -> BotScreen.receiveItems(payload.key(), payload.stacks()));
    }
}
