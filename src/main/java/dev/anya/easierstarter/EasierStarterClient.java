package dev.anya.easierstarter;

import dev.anya.easierstarter.client.ClientHooks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;

@Mod(value = EasierStarter.MOD_ID, dist = Dist.CLIENT)
public final class EasierStarterClient {
    public EasierStarterClient() {
        ClientHooks.initialize();
        if (Boolean.getBoolean("easierstarter.ci.client")) {
            try { Class.forName("dev.anya.easierstarter.ci.ClientProbe").getMethod("initialize").invoke(null); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException("CI client probe unavailable", e); }
        }
    }
}
