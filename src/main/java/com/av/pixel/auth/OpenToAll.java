package com.av.pixel.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Anyone may call this address. Every use needs a reason, because it skips sign-in. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OpenToAll {
    String reason();

    /** False when it also works while the database is away. Then it is not refused at such a time. */
    boolean needsDatabase() default true;
}
