package oxy.reversion.util.initializer;

import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.network.bedrock.InvalidPacketHandler;
import org.geysermc.geyser.network.bedrock.nethernet.NetherNetChannelInitialiser;
import org.geysermc.geyser.network.bedrock.nethernet.signaling.provider.GameOutcomeReporter;
import org.geysermc.geyser.session.GeyserSession;
import oxy.reversion.handler.ReversionUpstreamHandler;

/**
 * NetherNet counterpart of CustomServerInitializer.
 *
 * Geyser 2.12 uses NetherNetServer (not RaknetServer) when bedrock.transport=nethernet.
 * This initializer replaces the default LoginPacketHandler with ReversionUpstreamHandler,
 * which is the actual reversion functionality.
 */
public class CustomNetherNetChannelInitialiser extends NetherNetChannelInitialiser {
    private final GeyserImpl geyser;

    public CustomNetherNetChannelInitialiser(GeyserImpl geyser) {
        super(geyser);
        this.geyser = geyser;
    }

    public CustomNetherNetChannelInitialiser(GeyserImpl geyser, GameOutcomeReporter outcomes) {
        super(geyser, outcomes);
        this.geyser = geyser;
    }

    @Override
    public void initSession(BedrockServerSession bedrockServerSession) {
        try {
            bedrockServerSession.setLogging(this.geyser.config().debugMode());
            GeyserSession session = new GeyserSession(
                    this.geyser,
                    bedrockServerSession,
                    this.getEventLoopGroup().next()
            );

            // Same linkage as GeyserServerInitializer.initSession
            if (!bedrockServerSession.isSubClient()) {
                InvalidPacketHandler handler = bedrockServerSession.getPeer()
                        .getChannel().pipeline().get(InvalidPacketHandler.class);
                if (handler != null) {
                    handler.setSession(session);
                }
            }

            // This is the whole point of GeyserReversion
            bedrockServerSession.setPacketHandler(new ReversionUpstreamHandler(this.geyser, session));
        } catch (Throwable e) {
            this.geyser.getLogger().error("Error occurred while initializing player!", e);
            bedrockServerSession.disconnect(e.getMessage());
        }
    }
}
