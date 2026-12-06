package oxy.reversion.util;

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.v944.Bedrock_v944;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.network.bedrock.GameProtocol;

import java.lang.reflect.Method;

/**
 * Geyser 2.12.1 bundles the v944 codec inside the jar, but GameProtocol only
 * registers 2168/2169/2193/2225 in SUPPORTED_BEDROCK_CODECS. LoginPacketHandler
 * rejects every other protocol as "client outdated" (26.40~26.66 only).
 *
 * On top of that, GeyserReversion's own translation target is v944
 * (TARGET_CODEC). While Geyser does not recognise 944, the translated packets
 * are rejected too - so the whole reversion chain is dead, not just native
 * 944 clients.
 *
 * Registering v944 reflectively at startup fixes both at once:
 *   - a native protocol-944 client (MC 26.13 / RakNet) passes Geyser's version check
 *   - the reversion translator's v944 target becomes a valid Geyser protocol again,
 *     so every older version translated to v944 reaches a Geyser that understands it.
 *
 * This is deliberately reflection-only: GameProtocol.register is private static,
 * and we do not want a hard compile-time dependency on its signature.
 */
public final class LegacyProtocolRegistrar {
    private LegacyProtocolRegistrar() {}

    private static final int LEGACY_PROTOCOL = 944;

    public static void registerV944() {
        try {
            Method getCodec = GameProtocol.class.getDeclaredMethod("getBedrockCodec", int.class);
            getCodec.setAccessible(true);

            if (getCodec.invoke(null, LEGACY_PROTOCOL) != null) {
                GeyserImpl.getInstance().getLogger().info(
                        "[GeyserReversion] protocol 944 already supported by Geyser; skip registration");
                return;
            }

            Method register = GameProtocol.class.getDeclaredMethod("register", BedrockCodec.class, String[].class);
            register.setAccessible(true);
            register.invoke(null, Bedrock_v944.CODEC, new String[] { "26.13" });

            boolean ok = getCodec.invoke(null, LEGACY_PROTOCOL) != null;
            GeyserImpl.getInstance().getLogger().info(
                    "[GeyserReversion] legacy protocol v944 registration " + (ok ? "OK" : "FAILED"));
        } catch (Throwable t) {
            // Never let an optional compatibility patch take Geyser down.
            GeyserImpl.getInstance().getLogger().error(
                    "[GeyserReversion] failed to register legacy protocol v944", t);
        }
    }
}
