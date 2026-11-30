package dev.anya.easierstarter;

import com.mojang.logging.LogUtils;
import dev.anya.easierstarter.network.StarterNetwork;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

@Mod(EasierStarter.MOD_ID)
public final class EasierStarter {
    public static final String MOD_ID = "easierstarter";
    public static final Logger LOGGER = LogUtils.getLogger();
    private static StarterService service;
    public static StarterService service() { return service; }
    public EasierStarter(IEventBus modBus) {
        modBus.addListener(StarterNetwork::register);
        if (Boolean.getBoolean("easierstarter.ci")) modBus.addListener((RegisterGameTestsEvent event) -> {
            try { event.register(Class.forName("dev.anya.easierstarter.ci.StarterGameTests")); }
            catch (ClassNotFoundException e) { throw new IllegalStateException("CI GameTests unavailable", e); }
        });
        NeoForge.EVENT_BUS.addListener(this::commands);
        NeoForge.EVENT_BUS.addListener(this::started);
        NeoForge.EVENT_BUS.addListener(this::stopping);
        NeoForge.EVENT_BUS.addListener(this::logout);
        NeoForge.EVENT_BUS.addListener((OnDatapackSyncEvent event) -> {
            if (event.getPlayer() == null && service != null) service.onDataReload();
        });
        if (Boolean.getBoolean("easierstarter.ci.server")) {
            try { Class.forName("dev.anya.easierstarter.ci.ServerProbe").getMethod("initialize").invoke(null); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException("CI server probe unavailable", e); }
        }
    }
    private void started(ServerStartedEvent event) { service = new StarterService(event.getServer()); }
    private void stopping(ServerStoppingEvent event) { if (service != null) service.stop(); service = null; }
    private void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (service != null && event.getEntity() instanceof ServerPlayer player) service.disconnect(player);
    }
    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("easierstarter")
            .executes(ctx -> {
                if (service == null) { ctx.getSource().sendFailure(Component.literal("Starter service is loading.")); return 0; }
                service.open(ctx.getSource().getPlayerOrException()); return 1;
            })
            .then(Commands.literal("preview").requires(source -> source.hasPermission(2)).executes(ctx -> service == null ? 0 : service.preview(ctx.getSource())))
            .then(Commands.literal("reload").requires(source -> source.hasPermission(2)).executes(ctx -> service == null ? 0 : service.reload(ctx.getSource()))));
    }
}
