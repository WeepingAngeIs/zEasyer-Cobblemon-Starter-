package dev.anya.easierstarter.client;

import dev.anya.easierstarter.network.PickerState;
import dev.anya.easierstarter.network.StarterNetwork;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Loaded exclusively by the client-side mod entry point. */
public final class ClientHooks {
    private static final Set<String> DISMISSED_SESSIONS = new LinkedHashSet<>();
    private static boolean initialized;
    private static long lastOpenRequestNanos;

    private ClientHooks() {}

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        StarterNetwork.clientReceiver = ClientHooks::receive;
        NeoForge.EVENT_BUS.addListener(ClientHooks::opening);
    }

    private static void opening(ScreenEvent.Opening event) {
        Screen incoming = event.getNewScreen();
        if (incoming == null || !isOriginalStarterScreen(incoming)) return;
        event.setCanceled(true);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null) return;
        long now = System.nanoTime();
        if (now - lastOpenRequestNanos < 500_000_000L) return;
        lastOpenRequestNanos = now;
        StarterNetwork.send("OPEN", "", "", "", "");
    }

    private static boolean isOriginalStarterScreen(Screen screen) {
        for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if (name.equals("com.cobblemon.mod.common.client.gui.startselection.StarterSelectionScreen")
                    || name.equals("com.cobblemon.mod.common.client.gui.starter.StarterSelectionScreen")) return true;
        }
        return false;
    }

    public static void receive(PickerState state) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.player == null || minecraft.getConnection() == null || state == null) return;
            String status = state.status() == null ? "error" : state.status().toLowerCase(Locale.ROOT);
            String message = state.message() == null ? "" : state.message();
            switch (status) {
                case "offer", "refresh", "random_offer" -> {
                    if (state.roster() == null || state.entries() == null) {
                        minecraft.player.displayClientMessage(Component.literal("Starter roster was unavailable. Try again."), false);
                        return;
                    }
                    if (DISMISSED_SESSIONS.contains(state.sessionId())) return;
                    if (minecraft.screen instanceof PickerScreen screen) screen.acceptState(state);
                    else minecraft.setScreen(new PickerScreen(state));
                }
                case "success" -> {
                    if (minecraft.screen instanceof PickerScreen screen
                            && screen.matchesSession(state.sessionId())) minecraft.setScreen(null);
                    if (!message.isBlank()) minecraft.player.displayClientMessage(Component.literal(message), false);
                }
                default -> {
                    if (minecraft.screen instanceof PickerScreen screen) screen.showError(message);
                    else if (!message.isBlank()) minecraft.player.displayClientMessage(Component.literal(message), false);
                }
            }
        });
    }

    /** Closing a picker also dismisses late INSPECT replies for that same session. */
    static void dismiss(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return;
        DISMISSED_SESSIONS.add(sessionId);
        while (DISMISSED_SESSIONS.size() > 16) {
            DISMISSED_SESSIONS.remove(DISMISSED_SESSIONS.iterator().next());
        }
    }
}
