package com.av.pixel.auth.admin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Who asks, for the record of changes. */
public final class AdminCaller {

    public static final String KEY = "key";
    private static final String SERVER = "server";
    private static final String NAME = AdminCaller.class.getName();

    private AdminCaller () {
    }

    /** @param who the email of a session, or {@link #KEY} */
    public static void set (HttpServletRequest request, String who) {
        request.setAttribute(NAME, who);
    }

    /** The email, "key", or "server" when no admin is asking. */
    public static String who () {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes now
                && now.getRequest().getAttribute(NAME) instanceof String who ? who : SERVER;
    }

    /** True for scripts, which send the admin key instead of signing in. */
    public static boolean isKey () {
        return KEY.equals(who());
    }
}
