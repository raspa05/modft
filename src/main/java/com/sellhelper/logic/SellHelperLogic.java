package com.sellhelper.logic;

import com.sellhelper.config.SellHelperConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SellHelperLogic {

    private final AtomicBoolean active       = new AtomicBoolean(false);
    private final AtomicBoolean cycleRunning = new AtomicBoolean(false);
    private volatile boolean inFailback = false;
    private volatile boolean justRestocked = false;
    private volatile ScheduledFuture<?> resellTimer = null;
    private volatile ScheduledFuture<?> investTimer = null;
    private volatile boolean awaitingBalance = false;
    private volatile long balanceRequestedAt = 0L;

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "SellHelper-Scheduler");
                t.setDaemon(true);
                return t;
            });

    public void toggle() { if (active.get()) deactivate(); else activate(); }
    public boolean isActive() { return active.get(); }

    public void restartInvestTimer() {
        stopInvestTimer();
        if (active.get()) startInvestTimer();
    }

    public void onChatMessage(String message) { onChatMessage(message, false); }

    public void onChatMessage(String message, boolean overlay) {
        handleBalanceMessage(message);
        if (overlay) return;

        if (message.contains("oсвободите хранилище") || message.contains("арендуйте больше слотов на /ah rent!")) {
            if (active.get() && !inFailback) { inFailback = true; startFailbackTimer(); }
            return;
        }
        if (message.contains("У Вас купили") && message.contains("на /ah")) {
            stopReselTimer();
            inFailback = false;
            if (active.get()) scheduleAfter(this::startCycle, rnd(300, 600));
        }
    }

    private void activate() {
        if (active.compareAndSet(false, true)) {
            justRestocked = false;
            startInvestTimer();
            startCycle();
        }
    }

    private void deactivate() {
        active.set(false); cycleRunning.set(false);
        inFailback = false; justRestocked = false; awaitingBalance = false;
        stopReselTimer(); stopInvestTimer();
    }

    private void startCycle() {
        if (!active.get()) return;
        if (!cycleRunning.compareAndSet(false, true)) return;
        scheduler.execute(this::runCycle);
    }

    private void runCycle() {
        if (!active.get()) { cycleRunning.set(false); return; }
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (client.player == null || !active.get()) { cycleRunning.set(false); return; }
            SellHelperConfig cfg = SellHelperConfig.get();
            PlayerInventory inv = client.player.getInventory();
            int selSlot = inv.selectedSlot;

            ItemStack mainHand = inv.getStack(selSlot);
            if (isTarget(mainHand, cfg) && mainHand.getCount() >= cfg.amount) {
                justRestocked = false;
                handleSplit(selSlot, mainHand.getCount(), cfg);
                return;
            }
            for (int i = 0; i < 9; i++) {
                if (i == selSlot) continue;
                ItemStack s = inv.getStack(i);
                if (isTarget(s, cfg) && s.getCount() >= cfg.amount) {
                    justRestocked = false;
                    final int slot = i, count = s.getCount();
                    switchHotbarSlot(slot, () -> handleSplit(slot, count, cfg));
                    return;
                }
            }
            for (int i = 9; i <= 35; i++) {
                ItemStack s = inv.getStack(i);
                if (isTarget(s, cfg) && s.getCount() >= cfg.amount) {
                    justRestocked = false;
                    int free = findFreeHotbarSlot(inv);
                    if (free >= 0) {
                        final int invSlot = i;
                        moveInvToHotbar(invSlot, free, () -> { cycleRunning.set(false); startCycle(); });
                    } else doFailback(cfg);
                    return;
                }
            }
            if (cfg.storageStacks > 0 && !justRestocked) doRestock(cfg);
            else doAllSold();
        });
    }

    private void handleSplit(int hotbarSlot, int count, SellHelperConfig cfg) {
        if (count == cfg.amount) { scheduleAfter(() -> doSell(cfg), rnd(100, 200)); return; }
        openInventory(() -> splitStack(hotbarSlot, count, cfg.amount,
                () -> closeInventory(() -> doSell(cfg))));
    }

    private void splitStack(int hotbarSlot, int count, int amount, Runnable callback) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || !(client.currentScreen instanceof InventoryScreen)) { cycleRunning.set(false); return; }
            PlayerScreenHandler handler = client.player.playerScreenHandler;
            int emptySlot = -1;
            for (int i = 9; i <= 35; i++)
                if (handler.slots.get(i).getStack().isEmpty()) { emptySlot = i; break; }
            if (emptySlot == -1) {
                client.currentScreen.close();
                SellHelperConfig cfg = SellHelperConfig.get();
                scheduleAfter(() -> doFailback(cfg), rnd(150, 350));
                return;
            }
            int idx = 36 + hotbarSlot;
            client.interactionManager.clickSlot(handler.syncId, idx, 0, SlotActionType.PICKUP, client.player);
            for (int i = 0; i < (count - amount); i++)
                client.interactionManager.clickSlot(handler.syncId, emptySlot, 1, SlotActionType.PICKUP, client.player);
            client.interactionManager.clickSlot(handler.syncId, idx, 0, SlotActionType.PICKUP, client.player);
        });
        scheduleAfter(callback, rnd(150, 300));
    }

    private void doSell(SellHelperConfig cfg) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null) return;
            client.player.networkHandler.sendChatCommand("ah sell " + cfg.price);
        });
        scheduleAfter(() -> {
            cycleRunning.set(false);
            if (active.get() && !inFailback) startCycle();
        }, rnd(800, 1200));
    }

    private void openInventory(Runnable callback) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null) client.setScreen(new InventoryScreen(client.player));
        });
        scheduleAfter(callback, rnd(200, 400));
    }

    private void closeInventory(Runnable callback) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.currentScreen != null) client.currentScreen.close();
        });
        scheduleAfter(callback, rnd(150, 350));
    }

    private void switchHotbarSlot(int slot, Runnable callback) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null) return;
            client.player.getInventory().selectedSlot = slot;
            client.player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(slot));
        });
        scheduleAfter(callback, rnd(100, 200));
    }

    private void moveInvToHotbar(int invSlot, int hotbarSlot, Runnable callback) {
        openInventory(() -> {
            runOnMain(() -> {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client.player == null || !(client.currentScreen instanceof InventoryScreen)) { cycleRunning.set(false); return; }
                PlayerScreenHandler handler = client.player.playerScreenHandler;
                client.interactionManager.clickSlot(handler.syncId, invSlot, 0, SlotActionType.PICKUP, client.player);
                client.interactionManager.clickSlot(handler.syncId, 36 + hotbarSlot, 0, SlotActionType.PICKUP, client.player);
            });
            scheduleAfter(() -> closeInventory(callback), rnd(100, 300));
        });
    }

    private void doRestock(SellHelperConfig cfg) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null && active.get()) client.player.networkHandler.sendChatCommand("clan storage");
        });
        waitForStorageScreen(25, () -> takeStacks(cfg, 0), () -> {
            runOnMain(() -> {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client.player != null)
                    client.player.sendMessage(Text.literal("[SellHelper] Не удалось открыть /clan storage — останавливаюсь."), false);
            });
            doAllSold();
        });
    }

    private void waitForStorageScreen(int retriesLeft, Runnable onOpen, Runnable onFail) {
        scheduleAfter(() -> {
            if (!active.get()) { cycleRunning.set(false); return; }
            MinecraftClient client = MinecraftClient.getInstance();
            boolean[] open = {false};
            client.execute(() -> open[0] = client.currentScreen instanceof GenericContainerScreen);
            scheduleAfter(() -> {
                if (open[0]) onOpen.run();
                else if (retriesLeft <= 0) onFail.run();
                else waitForStorageScreen(retriesLeft - 1, onOpen, onFail);
            }, 100);
        }, 200);
    }

    private void takeStacks(SellHelperConfig cfg, int taken) {
        if (!active.get()) { cycleRunning.set(false); return; }
        if (taken >= cfg.storageStacks) { finishRestock(taken); return; }
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || !(client.currentScreen instanceof GenericContainerScreen screen)) {
                scheduleAfter(() -> finishRestock(taken), rnd(100, 200));
                return;
            }
            ScreenHandler handler = screen.getScreenHandler();
            int targetSlot = -1;
            for (int i = 0; i < handler.slots.size(); i++) {
                Slot slot = handler.slots.get(i);
                if (slot.inventory instanceof PlayerInventory) continue;
                if (isTarget(slot.getStack(), cfg)) { targetSlot = i; break; }
            }
            if (targetSlot < 0) { scheduleAfter(() -> finishRestock(taken), rnd(150, 300)); return; }
            client.interactionManager.clickSlot(handler.syncId, targetSlot, 0, SlotActionType.QUICK_MOVE, client.player);
            scheduleAfter(() -> takeStacks(cfg, taken + 1), rnd(200, 450));
        });
    }

    private void finishRestock(int taken) {
        closeInventory(() -> {
            cycleRunning.set(false);
            if (!active.get()) return;
            if (taken == 0) { doAllSold(); return; }
            justRestocked = true;
            if (!inFailback) startCycle();
        });
    }

    private static final Pattern MONEY_PATTERN = Pattern.compile(
            "(\\d[\\d\\s.,\\u00A0]*)(?:\\s*(кк|kk|млрд|млн|к|k|м|m|b)(?![а-яёa-z]))?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private void startInvestTimer() {
        SellHelperConfig cfg = SellHelperConfig.get();
        if (cfg.investMinutes <= 0) return;
        long periodMs = cfg.investMinutes * 60_000L;
        investTimer = scheduler.scheduleAtFixedRate(this::doInvest, periodMs, periodMs, TimeUnit.MILLISECONDS);
    }

    private void doInvest() {
        if (!active.get()) return;
        if (SellHelperConfig.get().investMinutes <= 0) return;
        awaitingBalance = true;
        balanceRequestedAt = System.currentTimeMillis();
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null && active.get()) client.player.networkHandler.sendChatCommand("bal");
        });
    }

    private void handleBalanceMessage(String message) {
        if (!awaitingBalance) return;
        if (System.currentTimeMillis() - balanceRequestedAt > 10_000L) { awaitingBalance = false; return; }
        Long balance = parseBalance(message);
        if (balance == null) return;
        awaitingBalance = false;
        long amount = balance - SellHelperConfig.get().investReserve;
        if (amount > 0) scheduleAfter(() -> sendInvest(amount), rnd(400, 900));
    }

    private void sendInvest(long amount) {
        runOnMain(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null && active.get()) {
                client.player.networkHandler.sendChatCommand("clan invest " + amount);
                client.player.sendMessage(Text.literal("[SellHelper] Инвест: " + amount), false);
            }
        });
    }

    private Long parseBalance(String message) {
        String[] lines = message.split("\n");
        for (String line : lines) {
            String l = line.toLowerCase(Locale.ROOT);
            if (l.contains("монеты") && !l.contains("биржа")) {
                Long v = extractAmount(line, l.indexOf("монеты"));
                if (v != null) return v;
            }
        }
        for (String line : lines) {
            String l = line.toLowerCase(Locale.ROOT);
            if (l.contains("биржа") || l.contains("токен") || l.contains("чардж")) continue;
            int idx = l.indexOf("баланс");
            if (idx < 0) idx = l.indexOf("счёт");
            if (idx < 0) idx = l.indexOf("счет");
            if (idx < 0) idx = l.indexOf("balance");
            if (idx < 0) continue;
            Long v = extractAmount(line, idx);
            if (v != null) return v;
        }
        return null;
    }

    private Long extractAmount(String line, int fromIdx) {
        Matcher m = MONEY_PATTERN.matcher(line.substring(fromIdx));
        if (!m.find()) return null;
        String num = m.group(1).replaceAll("[.,\\s\\u00A0]+$", "");
        String suffix = m.group(2);
        try {
            if (suffix != null && !suffix.isEmpty()) {
                String norm = num.replaceAll("[\\s\\u00A0]", "").replace(',', '.');
                if (norm.length() - norm.replace(".", "").length() > 1) norm = norm.replace(".", "");
                double value = Double.parseDouble(norm);
                long mult = switch (suffix.toLowerCase(Locale.ROOT)) {
                    case "к", "k" -> 1_000L;
                    case "кк", "kk", "м", "m", "млн" -> 1_000_000L;
                    case "млрд", "b" -> 1_000_000_000L;
                    default -> 1L;
                };
                return (long) (value * mult);
            }
            String clean = num.replaceAll("[\\s\\u00A0]", "");
            int p = Math.max(clean.lastIndexOf('.'), clean.lastIndexOf(','));
            if (p >= 0) {
                int fracLen = clean.length() - p - 1;
                if (fracLen != 3) {
                    String intPart = clean.substring(0, p).replaceAll("[.,]", "");
                    return intPart.isEmpty() ? 0L : Long.parseLong(intPart);
                }
                return Long.parseLong(clean.replaceAll("[.,]", ""));
            }
            return Long.parseLong(clean);
        } catch (Exception e) { return null; }
    }

    private void stopInvestTimer() {
        ScheduledFuture<?> t = investTimer;
        if (t != null) { t.cancel(false); investTimer = null; }
    }

    private void doFailback(SellHelperConfig cfg) {
        if (active.get() && !inFailback) {
            inFailback = true;
            cycleRunning.set(false);
            startFailbackTimer();
        }
    }

    private void startFailbackTimer() {
        stopReselTimer();
        doResell();
        resellTimer = scheduler.scheduleAtFixedRate(this::doResell, 63, 63, TimeUnit.SECONDS);
    }

    private void doResell() {
        if (!active.get()) return;
        SellHelperConfig cfg = SellHelperConfig.get();
        if (cfg.ahResell == 1) {
            runOnMain(() -> {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client.player != null && active.get()) client.player.networkHandler.sendChatCommand("ah resell");
            });
        } else {
            runOnMain(() -> {
                MinecraftClient client = MinecraftClient.getInstance();
                if (client.player != null && active.get()) client.player.networkHandler.sendChatCommand("ah");
            });
            waitForScreenThenClick(46, 10, () ->
                waitForScreenThenClick(52, 10, () ->
                    scheduleAfter(() -> closeInventory(() -> {}), rnd(200, 400))));
        }
    }

    private void waitForScreenThenClick(int slot, int retriesLeft, Runnable callback) {
        scheduleAfter(() -> {
            MinecraftClient client = MinecraftClient.getInstance();
            boolean[] clicked = {false};
            client.execute(() -> {
                if (client.currentScreen instanceof HandledScreen<?> screen) {
                    ScreenHandler handler = screen.getScreenHandler();
                    if (handler.slots.size() > slot) {
                        client.interactionManager.clickSlot(handler.syncId, slot, 0, SlotActionType.PICKUP, client.player);
                        clicked[0] = true;
                    }
                }
            });
            scheduleAfter(() -> {
                if (clicked[0] || retriesLeft <= 0) callback.run();
                else waitForScreenThenClick(slot, retriesLeft - 1, callback);
            }, 100);
        }, 200);
    }

    private void doAllSold() {
        active.set(false); cycleRunning.set(false);
        justRestocked = false; awaitingBalance = false;
        stopReselTimer(); stopInvestTimer();
        scheduler.execute(this::sendSystemNotification);
    }

    private void sendSystemNotification() {
        if (!SystemTray.isSupported()) return;
        try {
            SystemTray tray = SystemTray.getSystemTray();
            BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            TrayIcon icon = new TrayIcon(img, "SellHelper");
            icon.setImageAutoSize(true);
            tray.add(icon);
            icon.displayMessage("SellHelper", "Все товары проданы!", TrayIcon.MessageType.INFO);
            Thread.sleep(8_000);
            tray.remove(icon);
        } catch (Exception ignored) {}
    }

    private void stopReselTimer() {
        ScheduledFuture<?> t = resellTimer;
        if (t != null) { t.cancel(false); resellTimer = null; }
    }

    private boolean isTarget(ItemStack stack, SellHelperConfig cfg) {
        if (stack.isEmpty()) return false;
        Identifier id = Registries.ITEM.getId(stack.getItem());
        return id.toString().equals(cfg.itemId);
    }

    private int findFreeHotbarSlot(PlayerInventory inv) {
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isEmpty()) return i;
        return -1;
    }

    private void runOnMain(Runnable task) { MinecraftClient.getInstance().execute(task); }

    private void scheduleAfter(Runnable task, long delayMs) {
        scheduler.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }

    private long rnd(long min, long max) {
        return min + ThreadLocalRandom.current().nextLong(max - min + 1);
    }
}