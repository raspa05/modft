package com.sellhelper.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.sellhelper.SellHelperMod;
import com.sellhelper.config.SellHelperConfig;
import com.sellhelper.logic.SellHelperLogic;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

public class SellHelperCommand {

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommands.literal("sellhelper")
                        .then(ClientCommands.literal("set_item")
                                .executes(ctx -> setItem(ctx.getSource(), -1))
                                .then(ClientCommands.argument("amount", IntegerArgumentType.integer(1))
                                        .executes(ctx -> setItem(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "amount")))))
                        .then(ClientCommands.literal("set_price")
                                .then(ClientCommands.argument("price", LongArgumentType.longArg(0))
                                        .executes(ctx -> setPrice(ctx.getSource(), LongArgumentType.getLong(ctx, "price")))))
                        .then(ClientCommands.literal("ah_resell")
                                .then(ClientCommands.argument("mode", IntegerArgumentType.integer(0, 1))
                                        .executes(ctx -> setAhResell(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "mode")))))
                        .then(ClientCommands.literal("storage_stacks")
                                .then(ClientCommands.argument("stacks", IntegerArgumentType.integer(0))
                                        .executes(ctx -> setStorageStacks(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "stacks")))))
                        .then(ClientCommands.literal("invest")
                                .then(ClientCommands.argument("minutes", IntegerArgumentType.integer(0))
                                        .executes(ctx -> setInvest(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "minutes")))))
                        .then(ClientCommands.literal("invest_reserve")
                                .then(ClientCommands.argument("amount", LongArgumentType.longArg(0))
                                        .executes(ctx -> setInvestReserve(ctx.getSource(), LongArgumentType.getLong(ctx, "amount")))))));
    }

    private static int setItem(FabricClientCommandSource source, int amount) {
        ItemStack held = source.getPlayer().getMainHandItem();
        if (held.isEmpty()) { source.sendError(Component.literal("Держите предмет в руке!")); return 0; }
        SellHelperConfig config = SellHelperConfig.get();
        config.itemId = BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        config.amount = (amount == -1) ? held.getCount() : amount;
        config.save();
        source.sendFeedback(Component.literal("[SellHelper] Предмет: " + config.itemId + " x" + config.amount));
        return 1;
    }

    private static int setPrice(FabricClientCommandSource source, long price) {
        SellHelperConfig config = SellHelperConfig.get();
        config.price = price; config.save();
        source.sendFeedback(Component.literal("[SellHelper] Цена: " + price));
        return 1;
    }

    private static int setAhResell(FabricClientCommandSource source, int mode) {
        SellHelperConfig config = SellHelperConfig.get();
        config.ahResell = mode; config.save();
        String desc = (mode == 1) ? "команда /ah resell" : "GUI (слот 47 -> слот 53)";
        source.sendFeedback(Component.literal("[SellHelper] ah_resell: " + mode + " (" + desc + ")"));
        return 1;
    }

    private static int setStorageStacks(FabricClientCommandSource source, int stacks) {
        SellHelperConfig config = SellHelperConfig.get();
        config.storageStacks = stacks; config.save();
        source.sendFeedback(Component.literal(stacks > 0
                ? "[SellHelper] буду брать " + stacks + " стак(ов) из /clan storage, когда предмет закончится"
                : "[SellHelper] пополнение из /clan storage выключено"));
        return 1;
    }

    private static int setInvest(FabricClientCommandSource source, int minutes) {
        SellHelperConfig config = SellHelperConfig.get();
        config.investMinutes = minutes; config.save();
        SellHelperLogic logic = SellHelperMod.getLogic();
        if (logic != null) logic.restartInvestTimer();
        source.sendFeedback(Component.literal(minutes > 0
                ? "[SellHelper] каждые " + minutes + " мин: /bal -> /clan invest <весь баланс> (пока мод включён)"
                : "[SellHelper] инвестирование в клан выключено"));
        return 1;
    }

    private static int setInvestReserve(FabricClientCommandSource source, long amount) {
        SellHelperConfig config = SellHelperConfig.get();
        config.investReserve = amount; config.save();
        source.sendFeedback(Component.literal(amount > 0
                ? "[SellHelper] неснижаемый остаток: " + amount + " (всё, что сверху — в клан)"
                : "[SellHelper] в клан будет вкладываться весь баланс"));
        return 1;
    }
}