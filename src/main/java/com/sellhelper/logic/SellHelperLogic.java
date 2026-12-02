package com.sellhelper.logic;

import com.sellhelper.config.SellHelperConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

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
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> {
            if (client.player == null || !active.get()) { cycleRunning.set(false); return; }
            SellHelperConfig cfg = SellHelperConfig.get();
            Inventory inv = client.player.getInventory();
            int selSlot = inv.getSelectedSlot();

            ItemStack mainHand = inv.getItem(selSlot);
            if (isTarget(mainHand, cfg) && mainHand.getCount() >= cfg.amount) {
                justRestocked = false;
                handleSplit(selSlot, mainHand.getCount(), cfg);
                return;
            }
            for (int i = 0; i < 9; i++) {
                if (i == selSlot) continue;
                ItemStack s = inv.getItem(i);
                if (isTarget(s, cfg) && s.getCount() >= cfg.amount) {
                    justRestocked = false;
                    final int slot = i, count = s.getCount();
                    switchHotbarSlot(slot, () -> handleSplit(slot, count, cfg));
                    return;
                }
            }
            for (int i = 9; i <= 35; i++) {
                ItemStack s = inv.getItem(i);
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
            Minecraft client = Minecraft.getInstance();
            if (client.player == null || !(client.gui.screen() instanceof InventoryScreen)) { cycleRunning.set(false); return; }
            InventoryMenu menu = client.player.inventoryMenu;
            int emptySlot = -1;
            for (int i = 9; i <= 35; i++)
                if (menu.slots.get(i).getItem().isEmpty()) { emptySlot = i; break; }
            if (emptySlot == -1) {
                client.gui.screen().onClose();
                SellHelperConfig cfg = SellHelperConfig.get();
                scheduleAfter(() -> doFailback(cfg), rnd(150, 350));
                return;
            }
            int idx = 36 + hotbarSlot;
            client.gameMode.handleContainerInput(menu.containerId, idx, 0, ContainerInput.PICKUP, client.player);
            for (int i = 0; i < (count - amount); i++)
                client.gameMode.handleContainerInput(menu.containerId, emptySlot, 1, ContainerInput.PICKUP, client.player);
            client.gameMode.handleContainerInput(menu.containerId, idx, 0, ContainerInput.PICKUP, client.player);
        });
        scheduleAfter(callback, rnd(150, 300));
    }

    private void doSell(SellHelperConfig cfg) {
        runOnMain(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.player == null) return;
            client.player.connection.sendCommand("ah sell " + cfg.price);
        });
        scheduleAfter(() -> {
            cycleRunning.set(false);
            if (active.get() && !inFailback) startCycle();
        }, rnd(800, 1200));
    }

    private void openInventory(Runnable callback) {
        runOnMain(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.player != null) client.gui.setScreen(new InventoryScreen(client.player));
        });
        scheduleAfter(callback, rnd(200, 400));
    }

    private void closeInventory(Runnable callback) {
        runOnMain(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.gui.screen() != null) client.gui.screen().onClose();
        });
        scheduleAfter(callback, rnd(150, 350));
    }

    private void switchHotbarSlot(int slot, Runnable callback) {
        runOnMain(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.player == null) return;
            client.player.getInventory().setSelectedSlot(slot);
            client.player.connection.send(new ServerboundSetCarriedItemPacket(slot));
        });
        scheduleAfter(callback, rnd(100, 200));
    }

    private void moveInvToHotbar(int invSlot, int hotbarSlot, Runnable callback) {
        openInventory(() -> {
            runOnMain(() -> {
                Minecraft client = Minecraft.getInstance();
                if (client.player == null || !(client.gui.screen() instanceof InventoryScreen)) { cycleRunning.set(false); return; }
                InventoryMenu menu = client.player.inventoryMenu;
                client.gameMode.handleContainerInput(menu.containerId, invSlot, 0, ContainerInput.PICKUP, client.player);
                client.gameMode.handleContainerInput(menu.containerId, 36 + hotbarSlot, 0, ContainerInput.PICKUP, client.player);
            });
            scheduleAfter(() -> closeInventory(callback), rnd(100, 300));
        });
    }

    private void doRestock(SellHelperConfig cfg) {
        runOnMain(() -> {
            Minecraft client = Minecraft.getInstance();
            if (client.player != null && active.get()) client.player.connection.sendCommand("clan storage");
        });
        waitForStorageScreen(25, () -> takeStacks(cfg, 0), () -> {
            runOnMain(() -> {
                Minecraft client = Minecraft.getInstance();
                if (client.player != null)
                    client.player.sendSystemMessage(Component.literal("[SellHelper] Не удалось открыть /clan storage — останавливаюсь."));
            });
            doAllSold();
        });
    }

    private void waitForStorageScreen(int retriesLeft, Runnable onOpen, Runnable onFail) {
        scheduleAfter(() -> {
            if (!active.get()) { cycleRunning.set(false); return; }
            Minecraft client = Minecraft.getInstance();
            boolean[] open = {false};
            client.execute(() -> open[0] = client.gui.screen() instanceof ContainerScreen);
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
            Minecraft client = Minecraft.getInstance();
            if (client.player == null || !(client.gui.screen() instanceof ContainerScreen screen)) {
                scheduleAfter(() -> finishRestock(taken), rnd(100, 200));
                return;
            }
            AbstractContainerMenu menu = screen.getMenu();
            int targetSlot = -1;
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                if (slot.container instanceof Inventory) continue;
                if (isTarget(slot.getItem(), cfg)) { targetSlot = i; break; }
            }
            if (targetSlot < 0) { scheduleAfter(() -> finishRestock(taken), rnd(150, 300)); return; }
            client.gameMode.handleContainerInput(menu.containerId, targetSlot, 0, ContainerInput.QUICK_MOVE, client.player);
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
            Minecraft client = Minecraft.getInstance();
            if (client.player != null && active.get()) client.player.connection.sendCommand("bal");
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
            Minecraft client = Minecraft.getInstance();
            if (client.player != null && active.get()) {
                client.player.connection.sendCommand("clan invest " + amount);
                client.player.sendSystemMessage(Component.literal("[SellHelper] Инвест: " + amount));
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
                Minecraft client = Minecraft.getInstance();
                if (client.player != null && active.get()) client.player.connection.sendCommand("ah resell");
            });
        } else {
            runOnMain(() -> {
                Minecraft client = Minecraft.getInstance();
                if (client.player != null && active.get()) client.player.connection.sendCommand("ah");
            });
            waitForScreenThenClick(46, 10, () ->
                waitForScreenThenClick(52, 10, () ->
                    scheduleAfter(() -> closeInventory(() -> {}), rnd(200, 400))));
        }
    }

    private void waitForScreenThenClick(int slot, int retriesLeft, Runnable callback) {
        scheduleAfter(() -> {
            Minecraft client = Minecraft.getInstance();
            boolean[] clicked = {false};
            client.execute(() -> {
                if (client.gui.screen() instanceof AbstractContainerScreen<?> screen) {
                    AbstractContainerMenu menu = screen.getMenu();
                    if (menu.slots.size() > slot) {
                        client.gameMode.handleContainerInput(menu.containerId, slot, 0, ContainerInput.PICKUP, client.player);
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
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id.toString().equals(cfg.itemId);
    }

    private int findFreeHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) if (inv.getItem(i).isEmpty()) return i;
        return -1;
    }

    private void runOnMain(Runnable task) { Minecraft.getInstance().execute(task); }

    private void scheduleAfter(Runnable task, long delayMs) {
        scheduler.schedule(task, delayMs, TimeUnit.MILLISECONDS);
    }

    private long rnd(long min, long max) {
        return min + ThreadLocalRandom.current().nextLong(max - min + 1);
    }
}