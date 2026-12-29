package com.av.pixel.safety;

import com.av.pixel.apple.AppleKey;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.service.ModerationPolicy;
import com.av.pixel.service.ModerationPolicy.DetectedLabel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** Stops the start of a server that real people would use without the safety check or without private storage. */
@Component
@Slf4j
public class LiveGuard {

    static final int ADULT = 18;
    /** Amazon must be at most this sure before we refuse. A higher number in the settings would let too much through. */
    static final double SUREST = 80;
    /** From the fixed list of AmazonCheck, where the setting can change the numbers */
    private static final List<String> SEXUAL = List.of("Explicit", "Explicit Nudity", "Explicit Sexual Activity", "Sex Toys");

    public LiveGuard (Environment settings) {
        if (!ContentConfig.LIVE.equals(settings.getProperty("content.channel"))) {
            return;
        }
        List<String> wrong = new ArrayList<>();
        if (!"amazon".equals(settings.getProperty("safety.check", "amazon"))) {
            wrong.add("safety.check must be amazon");
        }
        if (!"s3".equals(settings.getProperty("files.store"))) {
            wrong.add("files.store must be s3");
        }
        if (!settings.getProperty("moderation.enabled", Boolean.class, true)) {
            wrong.add("moderation.enabled must be true");
        }
        if (settings.getProperty("moderation.fail-open", Boolean.class, false)) {
            wrong.add("moderation.fail-open must be false");
        }
        if (settings.getProperty("safety.adult-age", Integer.class, 20) < ADULT) {
            wrong.add("safety.adult-age must be at least " + ADULT);
        }
        if (settings.getProperty("admin.local-sign-in", Boolean.class, false)) {
            wrong.add("admin.local-sign-in must be false");
        }
        if (!isFal(settings.getProperty("engine.fal.queue", "https://queue.fal.run"))) {
            wrong.add("engine.fal.queue must be an https address of fal.run");
        }
        if (!"https://fal.run".equals(StringUtils.stripEnd(settings.getProperty("engine.fal.run", "https://fal.run").trim(), "/"))) {
            wrong.add("engine.fal.run must be https://fal.run");
        }
        if (!"https://api.fal.ai/v1".equals(StringUtils.stripEnd(settings.getProperty("engine.fal.api", "https://api.fal.ai/v1").trim(), "/"))) {
            wrong.add("engine.fal.api must be https://api.fal.ai/v1");
        }
        if (StringUtils.isNotBlank(settings.getProperty("apns.host"))) {
            wrong.add("apns.host must be empty");
        }
        if (!AmazonWords.REGIONS.contains(settings.getProperty("safety.words.region", "us-east-1"))) {
            wrong.add("safety.words.region must be one of " + String.join(" ", AmazonWords.REGIONS.stream().sorted().toList()));
        }
        for (String label : tooHigh(settings.getProperty("moderation.blocked-labels", ""))) {
            wrong.add("moderation.blocked-labels must have " + label + " at " + (int) SUREST + " or lower");
        }
        if (!wrong.isEmpty()) {
            throw new IllegalStateException("This server cannot be live: " + String.join(", ", wrong));
        }
        reportMissing(settings);
    }

    private static boolean isFal (String address) {
        try {
            URI queue = URI.create(address.trim());
            return "https".equalsIgnoreCase(queue.getScheme()) && queue.getHost() != null
                    && ("." + queue.getHost().toLowerCase()).endsWith(".fal.run");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static List<String> tooHigh (String blockedLabels) {
        // The setting comes last and wins, as in AmazonCheck.
        ModerationPolicy policy = new ModerationPolicy(String.join(":60,", SEXUAL) + ":60," + blockedLabels);
        return SEXUAL.stream().filter(label -> policy.firstBlocked(List.of(new DetectedLabel(label, null, SUREST))).isEmpty()).toList();
    }

    /** Without these nothing new can be made, but the old apps need this server too, so it starts. */
    private static void reportMissing (Environment settings) {
        if (StringUtils.isBlank(settings.getProperty("engine.fal.key"))) {
            log.error("[CRITICAL] engine.fal.key is empty. Every new item of the 8.0 app will be refused");
        }
        AppleKey push = new AppleKey(settings.getProperty("apns.team"), settings.getProperty("apns.key-id"), settings.getProperty("apns.key"));
        if (push.isThere() && !push.isReadable()) {
            log.error("[CRITICAL] apns.key cannot be read. Nobody gets a message about a finished item");
        }
        String callback = settings.getProperty("jobs.callback-url");
        if (StringUtils.isBlank(callback)) {
            return;
        }
        if (!StringUtils.startsWithIgnoreCase(callback.trim(), "https://")) {
            log.error("[CRITICAL] jobs.callback-url is not an https address. Messages of the AI company will not arrive");
        }
        if (StringUtils.isBlank(settings.getProperty("engine.fal.user-id"))) {
            log.error("[CRITICAL] engine.fal.user-id is empty. Messages meant for somebody else cannot be told apart");
        }
    }
}
