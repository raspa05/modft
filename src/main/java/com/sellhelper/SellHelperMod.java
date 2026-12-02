package com.sellhelper;

import com.sellhelper.command.SellHelperCommand;
import com.sellhelper.hud.SellHelperHud;
import com.sellhelper.keybind.SellHelperKeybind;
import com.sellhelper.logic.SellHelperLogic;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;

public class SellHelperMod implements ClientModInitializer {
    public static final String MOD_ID = "sellhelper";
    private static SellHelperLogic logic;

    @Override
    public void onInitializeClient() {
        logic = new SellHelperLogic();
        SellHelperKeybind.register();
        SellHelperCommand.register();
        SellHelperHud.register(logic);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (SellHelperKeybind.TOGGLE.consumeClick()) logic.toggle();
        });

        ClientReceiveMessageEvents.CHAT.register(
                (message, signed, sender, params, ts) -> logic.onChatMessage(message.getString(), false));
        ClientReceiveMessageEvents.GAME.register(
                (message, overlay) -> logic.onChatMessage(message.getString(), overlay));
    }

    public static SellHelperLogic getLogic() { return logic; }
}