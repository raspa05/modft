package com.sellhelper.hud;

import com.sellhelper.logic.SellHelperLogic;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public class SellHelperHud {

    // кэшируем, чтобы не аллоцировать каждый кадр
    private static final Component LABEL = Component.literal("\u2714 SellHelper Active");

    public static void register(SellHelperLogic logic) {
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.CROSSHAIR,
                Identifier.fromNamespaceAndPath("sellhelper", "overlay"),
                (graphics, tickDelta) -> {
                    if (!logic.isActive()) return;

                    Minecraft client = Minecraft.getInstance();
                    // новый HUD-API сам не скрывает элемент при F1 — проверяем вручную
                    if (client.player == null || client.gui.hud.isHidden()) return;

                    // 100 px правее центра прицела, по вертикали по центру
                    int x = graphics.guiWidth()  / 2 + 100;
                    int y = graphics.guiHeight() / 2 - 4;

                    graphics.text(client.font, LABEL, x, y, 0xFF55FF55, true); // ARGB с 1.21.6!
                }
        );
    }
}