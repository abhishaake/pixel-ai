package com.av.pixel.accounts;

import jakarta.servlet.http.HttpServletRequest;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a request comes from, for limits: one IPv4 address, or the first half of an IPv6 address, because a single
 * home or phone owns all addresses behind that half.
 * <p>
 * Anybody can write X-Forwarded-For. It counts only when the connection itself comes from inside our own network,
 * which means from our proxy, and then only its last entry, which is the one the proxy added.
 */
public final class ClientAddress {

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(:\\d+)?");
    private static final Pattern IPV6 = Pattern.compile("\\[?([0-9a-fA-F:.]*:[0-9a-fA-F:.]*)(%[^\\]]*)?(](:\\d+)?)?");

    private static final String HALF = "::/64";

    private ClientAddress () {
    }

    public static String of (HttpServletRequest request) {
        return key(client(request));
    }

    private static InetAddress client (HttpServletRequest request) {
        InetAddress peer = parse(request.getRemoteAddr());
        if (peer == null || !isOurs(peer)) {
            return peer;
        }
        // A proxy may add a line of its own instead of adding to the line it got. The last line is always newest.
        List<String> lines = Collections.list(request.getHeaders("X-Forwarded-For"));
        if (lines.isEmpty()) {
            return peer;
        }
        String last = lines.getLast();
        InetAddress client = parse(last.substring(last.lastIndexOf(',') + 1).trim());
        return client == null ? peer : client;
    }

    /** Whether {@link #of} gives an address of our own network. Then nobody told us who really asks. */
    public static boolean isOurs (HttpServletRequest request) {
        InetAddress client = client(request);
        return client == null || isOurs(client);
    }

    /** What {@link #of} gives, and for IPv6 also the two larger networks around it, because one person can own those too. */
    public static List<String> networks (String address) {
        if (!address.endsWith(HALF)) {
            return List.of(address);
        }
        String[] parts = address.substring(0, address.length() - HALF.length()).split(":");
        String large = String.join(":", parts[0], parts[1], parts[2]);
        String middle = Integer.toHexString(Integer.parseInt(parts[3], 16) & 0xff00);
        return List.of(address, large + ":" + middle + "::/56", large + "::/48");
    }

    private static boolean isOurs (InetAddress address) {
        byte[] bytes = address.getAddress();
        boolean privateIpv6 = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
        return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress() || privateIpv6;
    }

    private static String key (InetAddress address) {
        if (address == null) {
            return "unknown";
        }
        if (address instanceof Inet4Address) {
            return address.getHostAddress();
        }
        byte[] bytes = address.getAddress();
        List<String> half = new ArrayList<>();
        for (int i = 0; i < 8; i += 2) {
            half.add(Integer.toHexString((bytes[i] & 0xff) << 8 | bytes[i + 1] & 0xff));
        }
        return String.join(":", half) + HALF;
    }

    /** Only numbers. A name would make Java ask a name server. */
    private static InetAddress parse (String text) {
        if (text == null) {
            return null;
        }
        try {
            Matcher four = IPV4.matcher(text);
            if (four.matches()) {
                byte[] bytes = new byte[4];
                for (int i = 0; i < 4; i++) {
                    int part = Integer.parseInt(four.group(i + 1));
                    if (part > 255) {
                        return null;
                    }
                    bytes[i] = (byte) part;
                }
                return InetAddress.getByAddress(bytes);
            }
            Matcher six = IPV6.matcher(text);
            // The brackets make Java refuse everything that is not an address.
            return six.matches() ? InetAddress.getByName("[" + six.group(1) + "]") : null;
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
