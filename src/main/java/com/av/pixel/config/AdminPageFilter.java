package com.av.pixel.config;

import com.av.pixel.auth.admin.AdminPage;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.AllArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/** Hides the files of the admin page while it is off, and tells the browser what they may do. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@AllArgsConstructor
public class AdminPageFilter extends OncePerRequestFilter {

    private static final String PAGE = "/admin";
    private static final String ADDRESSES = "/api/v2/admin";
    private static final String SESSION = ADDRESSES + "/session";
    private static final String SIGN_IN = PAGE + "/sign-in.html";

    /** Nothing from outside, no text that becomes a script, and no other website around it */
    static final String POLICY = String.join("; ", "default-src 'none'", "script-src 'self'", "style-src 'self'", "img-src 'self' blob:",
            "media-src 'self' blob:", "connect-src 'self'", "base-uri 'none'", "form-action 'none'", "frame-ancestors 'none'",
            "require-trusted-types-for 'script'", "trusted-types 'none'");

    /** Only here may a script of Google run, so it never sees the rest of the page. */
    static final String SIGN_IN_POLICY = String.join("; ", "default-src 'none'", "script-src 'self' https://accounts.google.com/gsi/client",
            "style-src 'self' 'unsafe-inline' https://accounts.google.com/gsi/style", "connect-src 'self' https://accounts.google.com/gsi/",
            "frame-src https://accounts.google.com/gsi/", "img-src 'self'", "base-uri 'none'", "form-action 'none'", "frame-ancestors 'none'");

    private final AdminPage page;

    @Override
    protected void doFilterInternal (HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String address = address(request);
        boolean file = isIn(address, PAGE);
        if (!file && !isIn(address, ADDRESSES)) {
            chain.doFilter(request, response);
            return;
        }
        if ((file || address.equals(SESSION)) && !page.isOn(request)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        // An address that gives a file which never changes sets its own Cache-Control with setHeader.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        response.setHeader("X-Robots-Tag", "noindex");
        if (file) {
            boolean signIn = address.equals(SIGN_IN);
            response.setHeader("Referrer-Policy", signIn ? "strict-origin-when-cross-origin" : "same-origin");
            response.setHeader("Content-Security-Policy", signIn ? SIGN_IN_POLICY : POLICY);
        }
        if (address.equals(PAGE)) {
            // Written by hand, because behind a proxy Tomcat would put a wrong host in front.
            response.setStatus(HttpServletResponse.SC_FOUND);
            response.setHeader(HttpHeaders.LOCATION, request.getContextPath() + PAGE + "/");
        } else if (address.equals(PAGE + "/")) {
            request.getRequestDispatcher(PAGE + "/index.html").forward(request, response);
        } else {
            chain.doFilter(request, response);
        }
    }

    /** As Tomcat understands it: without %61, double slashes and ;x. In small letters, because some disks do not care. */
    private static String address (HttpServletRequest request) {
        String more = request.getPathInfo();
        return (request.getServletPath() + (more == null ? "" : more)).toLowerCase(Locale.ROOT);
    }

    private static boolean isIn (String address, String folder) {
        return address.equals(folder) || address.startsWith(folder + "/");
    }
}
