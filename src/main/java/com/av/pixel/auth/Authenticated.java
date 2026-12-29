package com.av.pixel.auth;

import com.av.pixel.enums.PermissionEnum;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(value = { ElementType.METHOD })
@Retention(RetentionPolicy.RUNTIME)
public @interface Authenticated {

    PermissionEnum[] permissions() default {};

    /** False: somebody who never signed in may not use it. */
    boolean guests() default true;
}
