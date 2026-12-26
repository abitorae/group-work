package groupwork.auth;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Resolves the same client address for rate limiting and auth logs. */
public final class ClientIp {
    private static final String XFF = "X-Forwarded-For";
    public static final ClientIp CONFIGURED = new ClientIp(
            System.getProperty("trusted.proxies", System.getenv("TRUSTED_PROXIES")));

    private final Set<String> trusted = new HashSet<>();

    public ClientIp(String proxies) {
        if (proxies == null || proxies.isBlank()) {
            return;
        }
        for (String proxy : proxies.split(",")) {
            String ip = literal(proxy.trim());
            if (ip != null) {
                trusted.add(ip);
            }
        }
    }

    public static String of(HttpServletRequest req) {
        return CONFIGURED.resolve(req);
    }

    public String resolve(HttpServletRequest req) {
        String remote = req.getRemoteAddr();
        if (remote == null || remote.isBlank()) {
            return "unknown";
        }
        if (trusted.isEmpty() || !trusted.contains(literal(remote))) {
            return remote;
        }
        // Multiple header lines form one chain. Never step past an invalid hop.
        var headers = req.getHeaders(XFF);
        if (headers != null) {
            String[] hops = String.join(",", Collections.list(headers)).split(",", -1);
            for (int i = hops.length - 1; i >= 0; i--) {
                String ip = literal(hops[i].trim());
                if (ip == null) {
                    break;
                }
                if (!trusted.contains(ip)) {
                    return ip;
                }
            }
        }
        return remote;
    }

    /** Accept IP literals only, without DNS lookups or IPv6 zone identifiers. */
    private static String literal(String value) {
        if (value.contains(":") && value.matches("[0-9a-fA-F:.]+")) {
            try {
                return InetAddress.getByName(value).getHostAddress();
            } catch (UnknownHostException invalid) {
                return null;
            }
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        for (String part : parts) {
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) {
                return null;
            }
        }
        return value;
    }
}
