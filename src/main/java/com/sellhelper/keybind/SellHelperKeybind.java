package com.sellhelper.keybind;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public class SellHelperKeybind {

    public static KeyMapping TOGGLE;

    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("sellhelper", "sellhelper"));

    public static void register() {
        TOGGLE = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.sellhelper.toggle",
                InputConstants.Type.KEYBOARD,          // SDL: KEYSYM больше не существует
                InputConstants.UNKNOWN.getValue(),     // по умолчанию не назначена, как и было
                CATEGORY
        ));
    }
}