package io.agentgateway.dataplane.auth;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.regex.Pattern;

public final class IpMatcher {

    private static final Pattern IPV4 = Pattern.compile(
            "((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+");

    private IpMatcher() {
    }

    public static boolean matches(String clientIp, List<String> whitelist) {
        if (whitelist == null || whitelist.isEmpty()) {
            return true;
        }
        byte[] client = parseIp(stripZone(clientIp));
        if (client == null) {
            return false;
        }
        for (String entry : whitelist) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            String[] parts = trimmed.split("/", 2);
            byte[] network = parseIp(stripZone(parts[0]));
            if (network == null || client.length != network.length) {
                continue;
            }
            int prefix = client.length * 8;
            if (parts.length == 2) {
                try {
                    prefix = Integer.parseInt(parts[1]);
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (prefix < 0 || prefix > client.length * 8) {
                    continue;
                }
            }
            if (prefixMatches(client, network, prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean prefixMatches(byte[] client, byte[] network, int prefix) {
        int fullBytes = prefix / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (client[i] != network[i]) {
                return false;
            }
        }
        int remainingBits = prefix % 8;
        if (remainingBits == 0) {
            return true;
        }
        int mask = (0xFF << (8 - remainingBits)) & 0xFF;
        return (client[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    private static byte[] parseIp(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        boolean v4 = IPV4.matcher(trimmed).matches();
        boolean v6 = trimmed.contains(":") && IPV6.matcher(trimmed).matches();
        if (!v4 && !v6) {
            return null;
        }
        try {
            byte[] address = InetAddress.getByName(trimmed).getAddress();
            if (address.length == 16 && isIpv4Mapped(address)) {
                byte[] mapped = new byte[4];
                System.arraycopy(address, 12, mapped, 0, 4);
                return mapped;
            }
            return address;
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    private static boolean isIpv4Mapped(byte[] address) {
        for (int i = 0; i < 10; i++) {
            if (address[i] != 0) {
                return false;
            }
        }
        return address[10] == (byte) 0xFF && address[11] == (byte) 0xFF;
    }

    private static String stripZone(String value) {
        if (value == null) {
            return null;
        }
        int zone = value.indexOf('%');
        return zone >= 0 ? value.substring(0, zone) : value;
    }
}
