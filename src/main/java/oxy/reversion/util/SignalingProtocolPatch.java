package oxy.reversion.util;

import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.network.bedrock.GameProtocol;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * NetherNet signaling protocol gate bypass.
 *
 * Geyser 2.12 NetherNet adds a signaling (HTTP/WebRTC) handshake BEFORE the
 * Bedrock LoginPacket. The server advertises only its own natively supported
 * protocol in PongData. A Bedrock client whose protocol is not advertised
 * aborts immediately with "multiplayer connection failed" - so the LoginPacket
 * reversion handler (ReversionUpstreamHandler) is never reached.
 *
 * This patch wraps the signaling MotdProvider and echoes back the client's
 * own protocol (ClientInfo.protocol) in the Pong reply. The client then
 * believes the server supports its version, proceeds to send the LoginPacket,
 * and ReversionUpstreamHandler performs the actual protocol translation.
 *
 * Everything is done via reflection so we do not need compile-time access to
 * cloudburst's shaded signaling classes.
 */
public final class SignalingProtocolPatch {
    private SignalingProtocolPatch() {}

    public static void patch(GeyserImpl geyser) throws Exception {
        Object server = geyser.getNetherNetServer();
        if (server == null) {
            geyser.getLogger().info("[GeyserReversion] No NetherNet server; skipping signaling patch");
            return;
        }

        Object signaling = getField(server, "signaling");
        if (signaling == null) {
            geyser.getLogger().warning("[GeyserReversion] signaling field is null; skipping signaling patch");
            return;
        }

        Object original = getField(signaling, "motdProvider");
        if (original == null) {
            geyser.getLogger().warning("[GeyserReversion] motdProvider is null; skipping signaling patch");
            return;
        }

        Class<?> motdInterface = findGetMotdInterface(original.getClass());
        if (motdInterface == null) {
            geyser.getLogger().warning("[GeyserReversion] Cannot locate MotdProvider interface on "
                    + original.getClass().getName());
            return;
        }

        Method getMotd = findMethod(motdInterface, "getMotd");
        Class<?>[] paramTypes = getMotd.getParameterTypes();
        int clientInfoIndex = -1;
        for (int i = 0; i < paramTypes.length; i++) {
            if (paramTypes[i].getSimpleName().equals("ClientInfo")) {
                clientInfoIndex = i;
                break;
            }
        }
        if (clientInfoIndex < 0) {
            geyser.getLogger().warning("[GeyserReversion] getMotd has no ClientInfo parameter; skipping");
            return;
        }

        InvocationHandler handler = new EchoProtocolHandler(geyser, original, getMotd, clientInfoIndex);
        Object wrapper = Proxy.newProxyInstance(motdInterface.getClassLoader(),
                new Class<?>[] { motdInterface }, handler);

        Field motdField = findField(signaling.getClass(), "motdProvider");
        motdField.setAccessible(true);
        motdField.set(signaling, wrapper);

        geyser.getLogger().info("[GeyserReversion] Signaling protocol echo installed (clientInfoIndex="
                + clientInfoIndex + ")");
    }

    private static final class EchoProtocolHandler implements InvocationHandler {
        private final GeyserImpl geyser;
        private final Object original;
        private final Method getMotd;
        private final int clientInfoIndex;
        private Method clientInfoProtocol;
        private Method pongProtocol;

        EchoProtocolHandler(GeyserImpl geyser, Object original, Method getMotd, int clientInfoIndex) {
            this.geyser = geyser;
            this.original = original;
            this.getMotd = getMotd;
            this.clientInfoIndex = clientInfoIndex;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (!method.getName().equals("getMotd")) {
                return method.invoke(original, args);
            }

            Object pong = getMotd.invoke(original, args);
            if (pong == null || args == null || args.length <= clientInfoIndex || args[clientInfoIndex] == null) {
                return pong;
            }

            try {
                Object clientInfo = args[clientInfoIndex];
                if (clientInfoProtocol == null) {
                    clientInfoProtocol = findMethod(clientInfo.getClass(), "protocol");
                }
                int clientProtocol = (Integer) clientInfoProtocol.invoke(clientInfo);
                if (clientProtocol <= 0) {
                    return pong;
                }

                // Conservative: only echo for protocols Geyser does not know at all.
                // Native/newer versions (26.40~26.66) must keep Geyser's own PongData
                // untouched - rebuilding it can break their signaling handshake.
                // Old RakNet clients never reach this HTTP path anyway.
                if (GameProtocol.getBedrockCodec(clientProtocol) != null) {
                    return pong;
                }

                if (pongProtocol == null) {
                    pongProtocol = findMethod(pong.getClass(), "protocol");
                }
                int advertised = (Integer) pongProtocol.invoke(pong);
                if (advertised == clientProtocol) {
                    return pong;
                }

                Object echoed = withProtocol(pong, clientProtocol);
                geyser.getLogger().info("[GeyserReversion] Signaling protocol echo: client=" + clientProtocol
                        + " advertised=" + advertised);
                return echoed;
            } catch (Throwable t) {
                geyser.getLogger().warning("[GeyserReversion] Failed to echo signaling protocol: " + t);
                return pong;
            }
        }
    }

    /**
     * Rebuild a PongData record with only the protocol field replaced.
     * Uses the record's public Builder via reflection, copying every other field.
     */
    private static Object withProtocol(Object pong, int protocol) throws Exception {
        Class<?> pongClass = pong.getClass();
        Class<?> builderClass = Class.forName(pongClass.getName() + "$Builder", true, pongClass.getClassLoader());
        Object builder = builderClass.getDeclaredConstructor().newInstance();

        for (Method setter : builderClass.getMethods()) {
            String name = setter.getName();
            if (!name.startsWith("set") || setter.getParameterCount() != 1) {
                continue;
            }
            String prop = name.substring(3);
            Object value;
            if (prop.equals("Protocol")) {
                value = protocol;
            } else {
                String getterName = Character.toLowerCase(prop.charAt(0)) + prop.substring(1);
                Method getter = tryMethod(pongClass, getterName);
                if (getter == null) {
                    continue;
                }
                value = getter.invoke(pong);
            }
            setter.invoke(builder, value);
        }
        return builderClass.getMethod("build").invoke(builder);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Field findField(Class<?> clazz, String name) throws NoSuchFieldException {
        Class<?> current = clazz;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Class<?> findGetMotdInterface(Class<?> clazz) {
        for (Class<?> iface : clazz.getInterfaces()) {
            if (tryMethod(iface, "getMotd") != null) {
                return iface;
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> clazz, String name) throws NoSuchMethodException {
        Method m = tryMethod(clazz, name);
        if (m == null) {
            throw new NoSuchMethodException(name + " on " + clazz.getName());
        }
        return m;
    }

    private static Method tryMethod(Class<?> clazz, String name) {
        for (Method m : clazz.getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        return null;
    }
}
