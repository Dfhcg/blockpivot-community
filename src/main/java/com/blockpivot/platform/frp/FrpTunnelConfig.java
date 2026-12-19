package com.blockpivot.platform.frp;

import java.util.List;
import java.util.Objects;

/** Structured tunnel config; token always comes from the platform, never from user input. */
public record FrpTunnelConfig(String protocol, String localIp, int localPort, String remotePort, boolean encrypted, boolean compressed) {
    private static final List<String> PROTOCOLS = List.of("tcp", "udp", "http", "https", "stcp");

    public FrpTunnelConfig {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(localIp, "localIp");
        if (!PROTOCOLS.contains(protocol)) throw new IllegalArgumentException("unsupported protocol");
        if (localPort < 1 || localPort > 65535) throw new IllegalArgumentException("invalid local port");
        if (remotePort == null || remotePort.isBlank() || remotePort.length() > 255) throw new IllegalArgumentException("invalid remote port");
    }

    public String toToml(String authToken) {
        Objects.requireNonNull(authToken, "authToken");
        if (authToken.isBlank()) throw new IllegalArgumentException("auth token required");
        return "serverAddr = \"127.0.0.1\"\n"
            + "serverPort = 7000\nauth.token = \"" + authToken + "\"\n"
            + "[[proxies]]\nname = \"" + protocol + "-" + localPort + "\"\n"
            + "type = \"" + protocol + "\"\nlocalIP = \"" + localIp + "\"\nlocalPort = " + localPort + "\n"
            + "remotePort = " + (protocol.equals("tcp") || protocol.equals("udp") ? remotePort : "\"" + remotePort + "\"") + "\n"
            + "transport.useEncryption = " + encrypted + "\n"
            + "transport.useCompression = " + compressed + "\n";
    }
}
