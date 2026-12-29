package com.av.pixel.auth;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.method.HandlerMethod;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** Fails when somebody adds an address without saying who may use it, or opens one to everybody by accident. */
class AccessRulesTest {

    private static final String KEY = "a-test-admin-key-with-at-least-32-characters";

    /** Adding a line here means: anyone on the internet may call this. */
    private static final Set<String> OPEN = new TreeSet<>(Set.of(
            "CallbackController.handleAdCallback",
            "EmailTrackingController.click",
            "EmailTrackingController.open",
            "ModelController.getModelConfig",
            "UserController.signIn",
            "UserController.signInWithCode",
            "AccountController.signIn",
            "AdminSessionController.end",
            "AdminSessionController.read",
            "AdminSessionController.start",
            "FalCallbackController.finished",
            "FileController.read",
            "FileController.write",
            "SessionController.start",
            "StepController.add",
            "UtilityController.health"));

    /** Adding a line here means: whoever is signed in on the admin page may call this. All others need the key. */
    private static final Set<String> PAGE = new TreeSet<>(Set.of(
            "AdminLogController.read",
            "ContentAdminController.goBack",
            "ContentAdminController.preview",
            "ContentAdminController.publish",
            "ContentAdminController.readDrafts",
            "ContentAdminController.removeDraft",
            "ContentAdminController.saveDrafts",
            "ContentAdminController.status",
            "ContentAdminController.turn",
            "ContentAdminController.upload",
            "ContentToolsController.check",
            "ContentToolsController.copy",
            "ContentToolsController.file",
            "ContentToolsController.focus",
            "ContentToolsController.overview",
            "ContentToolsController.picture",
            "ContentToolsController.restore",
            "ContentToolsController.rules",
            "ContentToolsController.sample",
            "CreditAdminController.give",
            "CreditAdminController.read",
            "CreditAdminController.stop",
            "EffectTestController.addPhoto",
            "EffectTestController.approve",
            "EffectTestController.file",
            "EffectTestController.list",
            "EffectTestController.photoFile",
            "EffectTestController.photos",
            "EffectTestController.price",
            "EffectTestController.read",
            "EffectTestController.reject",
            "EffectTestController.removePhoto",
            "EffectTestController.start",
            "EffectTestController.useAsSample",
            "HealthController.done",
            "HealthController.fal",
            "HealthController.read",
            "HealthController.turn",
            "HelpController.done",
            "HelpController.open",
            "NoticeAdminController.delete",
            "NoticeAdminController.features",
            "NoticeAdminController.funnel",
            "NoticeAdminController.messages",
            "NoticeAdminController.numbers",
            "NoticeAdminController.save",
            "NoticeAdminController.start",
            "NoticeAdminController.stop",
            "NoticeAdminController.suggestions",
            "NoticeAdminController.test",
            "OfferAdminController.read",
            "OfferAdminController.save",
            "OfferAdminController.people",
            "OfferAdminController.send"));

    @Test
    void everyAddressSaysWhoMayUseIt () throws Exception {
        List<String> withoutRule = new ArrayList<>();
        Set<String> open = new TreeSet<>();
        for (Method method : handlers()) {
            String name = method.getDeclaringClass().getSimpleName() + "." + method.getName();
            if (method.isAnnotationPresent(OpenToAll.class)) {
                open.add(name);
            } else if (!method.isAnnotationPresent(Authenticated.class) && !method.isAnnotationPresent(AdminOnly.class)
                    && !method.getDeclaringClass().isAnnotationPresent(AdminOnly.class)) {
                withoutRule.add(name);
            }
        }
        assertEquals(List.of(), withoutRule);
        assertEquals(OPEN, open);
    }

    @Test
    void everyAdminAddressSaysWhetherThePageMayUseIt () throws Exception {
        Set<String> page = new TreeSet<>(), keyOnly = new TreeSet<>();
        for (Method method : handlers()) {
            // As AccessRuleInterceptor reads it: the method counts more than the class
            AdminOnly rule = method.isAnnotationPresent(AdminOnly.class) ? method.getAnnotation(AdminOnly.class)
                    : method.getDeclaringClass().getAnnotation(AdminOnly.class);
            if (rule != null && !method.isAnnotationPresent(OpenToAll.class)) {
                (rule.page() ? page : keyOnly).add(method.getDeclaringClass().getSimpleName() + "." + method.getName());
            }
        }
        assertEquals(PAGE, page);
        // Too much for a click: mail to everybody, signing everybody out, and an approval without a look at a result
        assertTrue(keyOnly.containsAll(Set.of("BroadcastEmailController.broadcast", "AdminController.signOutEveryone", "ContentAdminController.approve")), keyOnly.toString());
    }

    @Test
    void adminAddressesNeedTheKey () throws Exception {
        HandlerMethod admin = handler("AdminController", "signOutEveryone");
        AccessRuleInterceptor rules = new AccessRuleInterceptor(KEY);
        assertTrue(rules.isAllowed(admin, KEY));
        assertFalse(rules.isAllowed(admin, KEY + "x"));
        assertFalse(rules.isAllowed(admin, ""));
        assertFalse(rules.isAllowed(admin, null));
    }

    @Test
    void theRuleOfAMethodCountsMoreThanTheOneOfItsClass () throws Exception {
        AccessRuleInterceptor rules = new AccessRuleInterceptor(KEY);
        for (String name : new String[]{"approve", "publish"}) {
            assertTrue(rules.isAllowed(handler("ContentAdminController", name), KEY));
            assertFalse(rules.isAllowed(handler("ContentAdminController", name), null));
        }
        // Everybody may open this one, although it stands in a class for the admin
        assertTrue(rules.isAllowed(handler("UtilityController", "health"), null));
    }

    @Test
    void adminAddressesAreOffWithoutAProperKey () throws Exception {
        HandlerMethod admin = handler("UtilityController", "sendMail");
        for (String key : new String[]{"", " ", "short", null}) {
            assertFalse(new AccessRuleInterceptor(key).isAllowed(admin, key), "key: " + key);
        }
        assertTrue(new AccessRuleInterceptor("").isAllowed(handler("UtilityController", "health"), null));
    }

    private static HandlerMethod handler (String type, String name) throws Exception {
        Method method = handlers().stream()
                .filter(m -> m.getDeclaringClass().getSimpleName().equals(type) && m.getName().equals(name))
                .findFirst().orElseThrow();
        return new HandlerMethod(mock(method.getDeclaringClass()), method);
    }

    private static List<Method> handlers () throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Method> handlers = new ArrayList<>();
        for (var bean : scanner.findCandidateComponents("com.av.pixel")) {
            for (Method method : Class.forName(bean.getBeanClassName()).getDeclaredMethods()) {
                if (AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) {
                    handlers.add(method);
                }
            }
        }
        assertTrue(handlers.size() > 40, "found only " + handlers.size());
        return handlers;
    }
}
