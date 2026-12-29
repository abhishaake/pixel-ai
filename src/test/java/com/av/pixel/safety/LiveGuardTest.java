package com.av.pixel.safety;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveGuardTest {

    private static final String[] GOOD = {"content.channel=live", "safety.check=amazon", "files.store=s3", "engine.fal.key=k",
            "jobs.callback-url=https://api.example.com", "engine.fal.user-id=u"};

    /** The settings of a good live server with some changed */
    private static void start (String... changed) {
        MockEnvironment settings = new MockEnvironment();
        for (String[] some : new String[][]{GOOD, changed}) {
            for (String line : some) {
                settings.setProperty(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        new LiveGuard(settings);
    }

    private static void assertRefused (String setting) {
        String text = assertThrows(IllegalStateException.class, () -> start(setting), setting).getMessage();
        assertTrue(text.contains(setting.substring(0, setting.indexOf('='))), text);
    }

    @Test
    void liveNeedsAmazonAndPrivateStorage () {
        assertDoesNotThrow(() -> start());
        assertRefused("safety.check=trust");
        assertRefused("files.store=folder");
        assertRefused("files.store=off");
        assertRefused("moderation.enabled=false");
        assertRefused("moderation.fail-open=true");
        assertRefused("admin.local-sign-in=true");
        assertDoesNotThrow(() -> start("content.channel=test", "safety.check=trust", "files.store=folder", "moderation.enabled=false",
                "moderation.fail-open=true", "safety.adult-age=0", "engine.fal.queue=http://localhost:9", "engine.fal.run=http://localhost:9", "engine.fal.api=http://localhost:9", "moderation.blocked-labels=Explicit:101"));
    }

    @Test
    void settingsLeftFromATestAreRefused () {
        assertRefused("safety.adult-age=0");
        assertRefused("safety.adult-age=17");
        assertDoesNotThrow(() -> start("safety.adult-age=18"));

        assertRefused("engine.fal.queue=http://localhost:8823");
        assertRefused("engine.fal.queue=http://queue.fal.run");
        assertRefused("engine.fal.queue=https://queue.fal.run.example.com");
        assertRefused("engine.fal.queue=https://queue.fal.run@example.com");
        assertRefused("engine.fal.queue=https://notfal.run");
        assertRefused("engine.fal.queue=");
        assertDoesNotThrow(() -> start("engine.fal.queue=https://queue.fal.run/"));

        assertRefused("engine.fal.run=http://localhost:8823");
        assertRefused("engine.fal.run=http://fal.run");
        assertRefused("engine.fal.run=https://queue.fal.run");
        assertRefused("engine.fal.run=https://fal.run.example.com");
        assertRefused("engine.fal.run=https://fal.run@example.com");
        assertRefused("engine.fal.run=");
        assertDoesNotThrow(() -> start("engine.fal.run=https://fal.run/"));

        assertRefused("engine.fal.api=http://localhost:8823");
        assertRefused("engine.fal.api=http://api.fal.ai/v1");
        assertRefused("engine.fal.api=https://api.fal.ai.example.com/v1");
        assertDoesNotThrow(() -> start("engine.fal.api=https://api.fal.ai/v1/"));

        assertRefused("apns.host=http://localhost:9");
        assertDoesNotThrow(() -> start("apns.host="));
    }

    /** In another region Amazon does not know what is unsafe, so every own idea would be refused. */
    @Test
    void wordsAreCheckedWhereAmazonCanDoIt () {
        assertRefused("safety.words.region=ap-south-1");
        assertRefused("safety.words.region=");
        assertDoesNotThrow(() -> start("safety.words.region=eu-west-1"));
        assertDoesNotThrow(() -> start("content.channel=test", "safety.words.region=ap-south-1"));
    }

    @Test
    void sexualPicturesCannotBeLetThrough () {
        assertRefused("moderation.blocked-labels=Explicit:101,Explicit Nudity:101");
        assertRefused("moderation.blocked-labels=Explicit:60,sex toys: 81");
        assertRefused("moderation.blocked-labels=Explicit Sexual Activity:NaN");
        assertDoesNotThrow(() -> start("moderation.blocked-labels=Explicit:80,Blood & Gore:99"));
        assertDoesNotThrow(() -> start("moderation.blocked-labels="));
    }

    @Test
    void whatIsMissingForTheNewAppIsReportedButTheOldAppsGoOn () {
        assertEquals(List.of(), reported());
        assertReported("engine.fal.key", "engine.fal.key=");
        assertReported("jobs.callback-url", "jobs.callback-url=http://api.example.com");
        assertReported("engine.fal.user-id", "engine.fal.user-id= ");
        // Without an address the server only looks, which works too
        assertEquals(List.of(), reported("jobs.callback-url=", "engine.fal.user-id="));
        assertEquals(List.of(), reported("content.channel=test", "engine.fal.key="));
    }

    @Test
    void aKeyForMessagesThatCannotBeReadIsReported () {
        List<String> lines = reported("apns.team=T", "apns.key-id=K", "apns.key=SECRET");
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().startsWith("[CRITICAL] apns.key") && !lines.getFirst().contains("SECRET"));
        assertEquals(List.of(), reported("apns.team=", "apns.key-id=K", "apns.key=SECRET"), "without all three there are just no messages");
        assertEquals(List.of(), reported("content.channel=test", "apns.team=T", "apns.key-id=K", "apns.key=SECRET"));
    }

    private static void assertReported (String name, String setting) {
        List<String> lines = reported(setting);
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.getFirst().startsWith("[CRITICAL] " + name), lines.toString());
    }

    private static List<String> reported (String... changed) {
        ListAppender<ILoggingEvent> lines = new ListAppender<>();
        lines.start();
        Logger log = (Logger) LoggerFactory.getLogger(LiveGuard.class);
        log.addAppender(lines);
        try {
            start(changed);
        } finally {
            log.detachAppender(lines);
        }
        List<String> texts = lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertFalse(texts.toString().contains("example.com"));
        return texts;
    }

    @Test
    void theStartOfTheServerStops () {
        ApplicationContextRunner server = new ApplicationContextRunner().withUserConfiguration(LiveGuard.class);
        server.withPropertyValues("content.channel=live", "safety.check=trust", "files.store=s3").run(context -> assertNotNull(context.getStartupFailure()));
        server.withPropertyValues("content.channel=live", "safety.check=amazon", "files.store=s3").run(context -> assertNull(context.getStartupFailure()));
        server.withPropertyValues("content.channel=live").run(context -> assertNotNull(context.getStartupFailure(), "nothing set is not enough"));
        server.run(context -> assertEquals(1, context.getBeansOfType(LiveGuard.class).size()));
    }
}
