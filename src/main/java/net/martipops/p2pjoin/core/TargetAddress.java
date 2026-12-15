package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Where the host helper forwards to: the server's own listener, as a numeric {@code ip:port}.
 *
 * <ul>
 *   <li>blank {@code server-ip} or a wildcard (0.0.0.0, ::) → the loopback of that family;</li>
 *   <li>an IP literal → itself;</li>
 *   <li>a hostname → resolved once at startup (Minecraft binds to its first address too).</li>
 * </ul>
 * The target is fixed when the helper starts; peers never choose it.
 */
public final class TargetAddress {
    @FunctionalInterface
    public interface Resolver {
        InetAddress resolve(String host) throws UnknownHostException;
    }

    private TargetAddress() {}

    public static String derive(String serverIp, int port, Resolver resolver) throws IOException {
        if (port < 1 || port > 65535) {
            throw new IOException("the server port " + port + " is not valid");
        }
        InetAddress addr;
        if (serverIp == null || serverIp.isBlank()) {
            addr = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } else {
            try {
                addr = resolver.resolve(serverIp.trim());
            } catch (UnknownHostException e) {
                throw new IOException("server-ip '" + serverIp + "' does not resolve", e);
            }
            if (addr.isAnyLocalAddress()) {
                addr = addr instanceof Inet6Address
                        ? InetAddress.getByAddress(new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
                        : InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            }
        }
        // A link-local IPv6 address only means something with an interface scope, which the helper's
        // target can't carry. Refuse it rather than silently dropping the scope.
        if (addr instanceof Inet6Address v6 && (v6.isLinkLocalAddress() || v6.getScopeId() != 0 || v6.getScopedInterface() != null)) {
            throw new IOException("server-ip '" + serverIp + "' is a link-local IPv6 address (needs an interface scope); "
                    + "use a loopback, LAN or public address, or leave server-ip blank");
        }
        String ip = addr.getHostAddress();
        return (addr instanceof Inet6Address ? "[" + ip + "]" : ip) + ":" + port;
    }
}
