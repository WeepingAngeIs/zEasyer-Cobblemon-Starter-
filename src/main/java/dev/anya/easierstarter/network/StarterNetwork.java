package dev.anya.easierstarter.network;

import com.google.gson.Gson;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import dev.anya.easierstarter.EasierStarter;

public final class StarterNetwork {
    private static final Gson GSON = new Gson();
    public static Consumer<PickerState> clientReceiver = state -> {};
    private StarterNetwork() {}
    public record Request(String action, String sessionId, String revision, String regionId, String entryId, String inspectionToken) implements CustomPacketPayload {
        public Request(String action, String sessionId, String revision, String regionId, String entryId) { this(action, sessionId, revision, regionId, entryId, ""); }
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("easierstarter", "request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
            (b, p) -> { b.writeUtf(p.action, 16); b.writeUtf(p.sessionId, 36); b.writeUtf(p.revision, 64); b.writeUtf(p.regionId, 128); b.writeUtf(p.entryId, 128); b.writeUtf(p.inspectionToken, 36); },
            b -> new Request(b.readUtf(16), b.readUtf(36), b.readUtf(64), b.readUtf(128), b.readUtf(128), b.readUtf(36)));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public record State(String json) implements CustomPacketPayload {
        public static final Type<State> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("easierstarter", "state"));
        public static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.of(
            (b, p) -> b.writeUtf(p.json, 262144), b -> new State(b.readUtf(262144)));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && EasierStarter.service() != null)
                EasierStarter.service().request(player, packet);
        }));
        registrar.playToClient(State.TYPE, State.CODEC, (packet, context) -> context.enqueueWork(() ->
            clientReceiver.accept(GSON.fromJson(packet.json(), PickerState.class))));
    }
    public static void send(String action, String sessionId, String revision, String regionId, String entryId) {
        send(action, sessionId, revision, regionId, entryId, "");
    }
    public static void send(String action, String sessionId, String revision, String regionId, String entryId, String inspectionToken) {
        PacketDistributor.sendToServer(new Request(action, sessionId, revision, regionId, entryId, inspectionToken));
    }
    public static void state(ServerPlayer player, PickerState state) {
        PacketDistributor.sendToPlayer(player, new State(encodeState(state)));
    }
    public static String encodeState(PickerState state) {
        String json = GSON.toJson(state);
        if (json.length() > 262144 || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 786432)
            throw new IllegalArgumentException("Roster is too large to synchronize. Shorten properties or reduce the number of regions.");
        return json;
    }
}
