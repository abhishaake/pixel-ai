package com.av.pixel.auth.admin;

import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.content.ContentConfig;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Whether there is an admin page, who may enter and from where. Off until client id, emails and address are all set.
 * With local sign-in it is only there for this computer, and nobody needs Google.
 */
@Component
@Slf4j
public class AdminPage {

    /** Stands for the email of whoever sits at this computer. */
    public static final String LOCAL = "local";
    /** The page sends it with every request. Another website cannot do that without asking us first. */
    public static final String HEADER = "X-Admin";

    /** Without those that look alike */
    private static final String CODE_LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final Pattern THIS_COMPUTER = Pattern.compile("(localhost|127\\.0\\.0\\.1)(:\\d{1,5})?");

    private final boolean local;
    private final String clientId;
    private final Set<String> emails;
    /** Null while the page is off, and with local sign-in */
    private final String origin;
    private final long testsPerDayMicros;
    /** Null without local sign-in. Only somebody who can read the log of this server knows it. */
    private final String localCode;

    public AdminPage (Environment settings) {
        this.local = settings.getProperty("admin.local-sign-in", Boolean.class, false);
        this.clientId = settings.getProperty("admin.google-client-id", "").trim();
        this.emails = list(settings.getProperty("admin.emails", "")).stream().map(IdentityVerifier::normalise)
                .filter(email -> email.contains("@")).collect(Collectors.toUnmodifiableSet());
        this.testsPerDayMicros = Math.max(0, settings.getProperty("admin.tests-per-day-usd", BigDecimal.class, BigDecimal.ZERO)
                .movePointRight(6).longValue());

        if (!clientId.isEmpty() && list(settings.getProperty("google.sign-in.client-ids", "")).contains(clientId)) {
            throw new IllegalStateException("admin.google-client-id must not be one of google.sign-in.client-ids. The admin page needs its own");
        }
        if (local && !(ContentConfig.TEST.equals(settings.getProperty("content.channel", ContentConfig.TEST))
                && "folder".equals(settings.getProperty("content.store")))) {
            throw new IllegalStateException("admin.local-sign-in needs content.channel test and content.store folder. It is only for trying things out");
        }

        String address = origin(settings.getProperty("admin.page-url", ""));
        String missing = clientId.isEmpty() ? "admin.google-client-id is empty" : emails.isEmpty() ? "admin.emails has no address"
                : address == null ? "admin.page-url must look like https://host" : null;
        this.origin = local || missing != null ? null : address;
        this.localCode = local ? newCode() : null;
        if (local) {
            log.warn("The admin page is on, without Google, for this computer only. The code for signing in is {}", localCode);
        } else if (missing == null) {
            log.info("The admin page is on");
        } else {
            log.info("The admin page is off: {}", missing);
        }
    }

    public boolean isLocal () {
        return local;
    }

    String localCode () {
        return localCode;
    }

    /** A program on this computer that passes requests on, such as nginx, makes strangers look local. They do not have the code. */
    public boolean isLocalCode (String code) {
        return localCode != null && code != null && MessageDigest.isEqual(localCode.getBytes(StandardCharsets.UTF_8),
                code.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    /** 59 bits, too many to guess, and few enough to type. */
    private static String newCode () {
        return new SecureRandom().ints(12, 0, CODE_LETTERS.length()).mapToObj(i -> CODE_LETTERS.substring(i, i + 1)).collect(Collectors.joining());
    }

    public String clientId () {
        return clientId;
    }

    /** The most that tests of effects may cost in one day. 0 means none. */
    public long testsPerDayMicros () {
        return testsPerDayMicros;
    }

    /** Whether the page is there for whoever sends this. */
    public boolean isOn (HttpServletRequest request) {
        return local ? isFromHere(request) : origin != null;
    }

    /** Asked with every request, so nobody stays in after a change of the settings. */
    public boolean mayEnter (String email) {
        return local ? LOCAL.equals(email) : origin != null && emails.contains(email);
    }

    /** Only our own page can change something. Another website may send a request, but not with this header and origin. */
    public boolean isFromPage (HttpServletRequest request) {
        String expected = local ? "http://" + request.getHeader(HttpHeaders.HOST) : origin;
        return isOn(request) && saysPage(request) && expected.equals(request.getHeader(HttpHeaders.ORIGIN));
    }

    public static boolean saysPage (HttpServletRequest request) {
        return "1".equals(request.getHeader(HEADER));
    }

    /** A proxy on this computer would make the whole world look local. Most leave traces, and for the others there is the code. */
    private static boolean isFromHere (HttpServletRequest request) {
        String host = request.getHeader(HttpHeaders.HOST);
        return isThisComputer(request.getRemoteAddr()) && host != null && THIS_COMPUTER.matcher(host).matches()
                && Collections.list(request.getHeaderNames()).stream().map(name -> name.toLowerCase(Locale.ROOT))
                .noneMatch(name -> name.equals("forwarded") || name.startsWith("x-forwarded-"));
    }

    private static boolean isThisComputer (String address) {
        try {
            // Tomcat always gives a number, so no name server is asked.
            return address != null && InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static List<String> list (String text) {
        return Arrays.stream(text.split(",")).map(String::trim).filter(StringUtils::isNotEmpty).toList();
    }

    /** What a browser sends as Origin for this address, or null when it is not a proper one. */
    private static String origin (String address) {
        try {
            URI uri = URI.create(StringUtils.removeEnd(address.trim(), "/"));
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || !StringUtils.isEmpty(uri.getPath()) || uri.getQuery() != null || uri.getFragment() != null) {
                return null;
            }
            return "https://" + uri.getHost().toLowerCase(Locale.ROOT) + (uri.getPort() == -1 || uri.getPort() == 443 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
