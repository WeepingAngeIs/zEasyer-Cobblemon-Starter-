package dev.anya.easierstarter;

import dev.anya.easierstarter.client.ClientHooks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;

@Mod(value = EasierStarter.MOD_ID, dist = Dist.CLIENT)
public final class EasierStarterClient {
    public EasierStarterClient() { ClientHooks.initialize(); }
}
