package com.av.pixel.auth;

import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.auth.admin.AdminSession;
import com.av.pixel.auth.admin.AdminSessions;
import com.av.pixel.helper.TransformUtil;
import com.av.pixel.mapper.ResponseMapper;
import com.av.pixel.response.base.Response;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/**
 * Refuses every address of ours that does not say who may use it: {@link OpenToAll}, {@link AdminOnly} or
 * {@link Authenticated}. Works on the chosen handler, not on the path, so an unusual spelling of a path cannot
 * get around it. Refusals look like a missing page. Only the admin page itself is told why, so that it can ask for a
 * new sign-in.
 */
@Component
@Slf4j
public class AccessRuleInterceptor implements HandlerInterceptor {

    public static final String ADMIN_HEADER = "X-Admin-Key";
    static final int MIN_ADMIN_KEY_LENGTH = 32;

    private static final String OUR_PACKAGE = "com.av.pixel";

    /** These change nothing, so a picture in the page may ask with them. A picture cannot send a header. */
    private static final Set<String> READING = Set.of("GET", "HEAD");

    private final byte[] adminKey;
    private final AdminPage page;
    private final AdminSessions sessions;
    /** Null in tests that have no database */
    private DatabaseWatch database;

    /** Without the admin page: only the key counts. */
    public AccessRuleInterceptor (String adminKey) {
        this(adminKey, null, null);
    }

    @Autowired
    public AccessRuleInterceptor (@Value("${admin.api-key:}") String adminKey, AdminPage page, AdminSessions sessions) {
        this.page = page;
        this.sessions = sessions;
        boolean usable = adminKey != null && adminKey.trim().length() >= MIN_ADMIN_KEY_LENGTH;
        this.adminKey = usable ? adminKey.trim().getBytes(StandardCharsets.UTF_8) : null;
        if (!usable) {
            log.warn("No admin key of at least {} characters is set. Scripts cannot use the admin addresses.", MIN_ADMIN_KEY_LENGTH);
        }
    }

    @Autowired(required = false)
    void setDatabase (DatabaseWatch database) {
        this.database = database;
    }

    @Override
    public boolean preHandle (HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod method) || !method.getBeanType().getName().startsWith(OUR_PACKAGE)) {
            return true;
        }
        AdminOnly admin = adminRule(method);
        boolean isAllowed = isAllowed(method, request.getHeader(ADMIN_HEADER));
        boolean needsSession = !isAllowed && admin != null && admin.page() && page != null && page.isOn(request);
        // Before anything has begun. Who may not come in hears nothing about the database
        if ((isAllowed || needsSession) && needsDatabase(method) && database != null && !database.isThereFor(request)) {
            ResponseEntity<Response<Object>> refusal = DatabaseWatch.refusal(request);
            write(response, refusal.getStatusCode().value(), refusal.getBody());
            return false;
        }
        if (isAllowed) {
            if (admin != null) {
                AdminCaller.set(request, AdminCaller.KEY);
            }
            return true;
        }
        if (needsSession) {
            return hasSession(request, response);
        }
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
        return false;
    }

    private boolean hasSession (HttpServletRequest request, HttpServletResponse response) throws IOException {
        AdminSession session = sessions.find(request);
        if (session == null) {
            if (AdminPage.saysPage(request)) {
                refuse(response, HttpStatus.UNAUTHORIZED, "admin", "Please sign in again.");
            } else {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
            return false;
        }
        if (!READING.contains(request.getMethod()) && !page.isFromPage(request)) {
            refuse(response, HttpStatus.FORBIDDEN, "origin", "This did not come from the admin page.");
            return false;
        }
        AdminCaller.set(request, session.getEmail());
        return true;
    }

    private static void refuse (HttpServletResponse response, HttpStatus status, String message, String text) throws IOException {
        write(response, status.value(), ResponseMapper.response(status, message, text).getBody());
    }

    private static void write (HttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(TransformUtil.toJson(body).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean needsDatabase (HandlerMethod method) {
        OpenToAll open = method.getMethodAnnotation(OpenToAll.class);
        return open == null || open.needsDatabase();
    }

    /** The method first: it can be stricter than its class. */
    private static AdminOnly adminRule (HandlerMethod method) {
        AdminOnly own = method.getMethodAnnotation(AdminOnly.class);
        return own == null ? method.getBeanType().getAnnotation(AdminOnly.class) : own;
    }

    /** Without a session of the admin page */
    boolean isAllowed (HandlerMethod method, String sentKey) {
        if (method.hasMethodAnnotation(OpenToAll.class)) {
            return true;
        }
        if (adminRule(method) != null) {
            return adminKey != null && sentKey != null
                    && MessageDigest.isEqual(adminKey, sentKey.getBytes(StandardCharsets.UTF_8));
        }
        // The sign-in check itself is done by Interceptor.
        return method.hasMethodAnnotation(Authenticated.class);
    }
}
