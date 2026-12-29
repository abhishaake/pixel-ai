package com.av.pixel.engines;

import com.av.pixel.engines.Engine.Sent;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Which addresses belong to fal. Answers contain addresses, and our key must not go anywhere else. */
class FalAddresses {

    private static final Pattern ENDPOINT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*(/[A-Za-z0-9_-][A-Za-z0-9._-]*)+");
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    /** Owners whose apps have one more part in front */
    private static final Set<String> SPACES = Set.of("workflows", "comfy");

    private final String queue;
    private final List<String> fileHosts;
    private final boolean local;

    FalAddresses (String queue, String fileHosts) {
        this.queue = StringUtils.stripEnd(StringUtils.trimToEmpty(queue), "/");
        this.fileHosts = Arrays.stream(StringUtils.defaultString(fileHosts).split(",")).map(host -> host.trim().toLowerCase())
                .filter(host -> !host.isEmpty()).toList();
        URI address = uri(this.queue);
        this.local = isLocal(address);
        if (!local && !isHttps(address)) {
            throw new IllegalArgumentException("engine.fal.queue must be an https address");
        }
    }

    /** True for a stand-in on this computer. Only then may anything go without https. */
    boolean isLocal () {
        return local;
    }

    /** @return null when the endpoint is not written like one */
    URI submit (String endpoint, String callback) {
        if (endpoint == null || !ENDPOINT.matcher(endpoint).matches()) {
            return null;
        }
        return uri(queue + "/" + endpoint
                + (callback == null ? "" : "?fal_webhook=" + URLEncoder.encode(callback, StandardCharsets.UTF_8)));
    }

    /** @return null when the address is not below our queue */
    URI inQueue (String address) {
        return address != null && address.startsWith(queue + "/") ? uri(address) : null;
    }

    /** @return null when the address is not one of fal's files */
    URI file (String address) {
        URI uri = uri(address);
        if (uri == null || uri.getHost() == null || uri.getUserInfo() != null) {
            return null;
        }
        if (local && isLocal(uri)) {
            return uri;
        }
        String host = uri.getHost().toLowerCase();
        boolean ours = fileHosts.stream().anyMatch(allowed -> host.equals(allowed) || host.endsWith("." + allowed));
        return ours && isHttps(uri) && (uri.getPort() == -1 || uri.getPort() == 443) ? uri : null;
    }

    static boolean isRequestId (String id) {
        return id != null && REQUEST_ID.matcher(id).matches();
    }

    /** The addresses of a work of which only the id is known. They contain the owner and the app, not the whole endpoint. */
    Sent of (String endpoint, String requestId) {
        if (submit(endpoint, null) == null || !isRequestId(requestId)) {
            return null;
        }
        String[] parts = endpoint.split("/");
        int length = Math.min(parts.length, SPACES.contains(parts[0]) ? 3 : 2);
        String base = queue + "/" + String.join("/", Arrays.copyOf(parts, length)) + "/requests/" + requestId;
        return new Sent(requestId, base + "/status", base, base + "/cancel");
    }

    static boolean isHttps (URI uri) {
        return uri != null && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null;
    }

    static boolean isLocal (URI uri) {
        return uri != null && "http".equalsIgnoreCase(uri.getScheme())
                && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
    }

    static URI uri (String address) {
        try {
            return address == null ? null : URI.create(address);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
