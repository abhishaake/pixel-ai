package com.av.pixel.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Only callers that send the server's admin key may use this address. What stands on a method counts more than what
 * stands on its class.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface AdminOnly {

    /** true also lets in who is signed in on the admin page. Whoever forgets it leaves the address closed for the page. */
    boolean page () default false;
}
