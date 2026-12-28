package com.av.pixel.help;

import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.credits.TriesMongo;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.help.HelpRequest.Kind;
import com.av.pixel.help.HelpRequest.State;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.JobService;
import com.av.pixel.jobs.JobService.About;
import com.av.pixel.library.OldItems;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class HelpServiceMongoTest {

    private static final String JOB = "00000000-0000-0000-0000-000000000001";
    private static final String OLD = "old:0123456789abcdef01234567:1";

    private final JobService jobs = mock(JobService.class);
    private final OldItems oldItems = mock(OldItems.class);
    private MoneyBench bench;
    private HelpService help;

    @BeforeEach
    void setUp () {
        bench = new MoneyBench();
        help = new HelpService(bench.mongo, new TriesMongo(bench.mongo), jobs, oldItems, bench.mail, new AdminLog(bench.mongo));
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private List<HelpRequest> all () {
        return bench.mongo.findAll(HelpRequest.class);
    }

    private void isRefused (int status, String code, Runnable call) {
        int before = all().size();
        Refusal refusal = assertThrows(Refusal.class, call::run);
        assertEquals(status + " " + code, refusal.getStatus().value() + " " + refusal.getData().get("code"));
        assertEquals(before, all().size());
    }

    @Test
    void aReportAndAQuestion () {
        help.report("P1", JOB, "sexual", "SECRET-TEXT");
        help.report("P1", JOB, "quality", null);
        help.ask("P1", "credits", "SECRET-QUESTION", null);
        help.ask("P1", "report", "x", OLD);
        List<HelpRequest> rows = all();
        assertEquals(List.of("report sexual " + JOB, "report quality " + JOB, "help credits null", "help report " + OLD),
                rows.stream().map(row -> row.getKind() + " " + row.getTopic() + " " + row.getJob()).toList());
        assertEquals("SECRET-TEXT", rows.getFirst().getText());
        assertTrue(rows.stream().allMatch(row -> row.getState() == State.open && row.getAt() != null && row.getUserCode().equals("P1")));
        assertTrue(!rows.toString().contains("SECRET"), "so it never gets into a log");

        ArgumentCaptor<String> mails = ArgumentCaptor.forClass(String.class);
        verify(bench.mail, times(4)).sendErrorMail(mails.capture());
        assertTrue(mails.getAllValues().getFirst().contains("report") && mails.getAllValues().getFirst().contains(rows.getFirst().getId()));
        assertTrue(mails.getAllValues().stream().noneMatch(mail -> mail.contains("SECRET") || mail.contains("P1") || mail.contains(JOB)));
    }

    @Test
    void whatIsMissingOrTooLong () {
        isRefused(400, "form", () -> help.ask("P1", null, "x", null));
        isRefused(400, "form", () -> help.ask("P1", "help", " ", null));
        isRefused(400, "form", () -> help.ask("P1", "a".repeat(61), "x", null));
        isRefused(400, "form", () -> help.ask("P1", "help", "a".repeat(1001), null));
        isRefused(400, "form", () -> help.report("P1", JOB, null, "x"));
        isRefused(400, "form", () -> help.report("P1", JOB, "other", "a".repeat(1001)));
        help.ask("P1", "a".repeat(60), "\uD83D\uDE00".repeat(1000), null);
        assertEquals(1, all().size(), "wrong ones did not count for the day");
        // Letters as the app counts them: 1000 of them are 2500 signs here
        help.ask("P1", "help", "क्षमी".repeat(500), null);
        isRefused(400, "form", () -> help.ask("P1", "help", "क्षमी".repeat(501), null));
        isRefused(400, "form", () -> help.ask("P1", "help", "a" + "\u0301".repeat(20_000), null));
    }

    @Test
    void theItemMustBeOnesOwn () {
        Refusal missing = Refusal.missing();
        doThrow(missing).when(jobs).require("P1", JOB);
        when(oldItems.read("P1", OLD)).thenThrow(missing);
        assertThrows(Refusal.class, () -> help.report("P1", JOB, "other", null));
        assertThrows(Refusal.class, () -> help.ask("P1", "report", "x", JOB));
        assertThrows(Refusal.class, () -> help.ask("P1", "report", "x", OLD));
        assertTrue(all().isEmpty());
        help.ask("P2", "report", "x", OLD);
    }

    @Test
    void fiveADay () {
        for (int i = 0; i < 5; i++) {
            help.ask("P1", "help", "x", null);
        }
        isRefused(429, "tries", () -> help.ask("P1", "help", "x", null));
        isRefused(429, "tries", () -> help.report("P1", JOB, "other", null));
        help.ask("P2", "help", "x", null);
    }

    @Test
    void ourMailboxIsNotFilled () {
        for (int i = 0; i < 52; i++) {
            help.ask("P" + i, "help", "x", null);
        }
        assertEquals(52, all().size());
        verify(bench.mail, times(50)).sendErrorMail(anyString());
    }

    @Test
    void aMailThatFailsLosesNothing () {
        doThrow(new IllegalStateException()).when(bench.mail).sendErrorMail(any());
        help.ask("P1", "help", "x", null);
        assertEquals(1, help.open().size());
    }

    @Test
    void theTeamWorksThroughTheList () {
        for (int i = 0; i < 3; i++) {
            help.ask("P1", "topic-" + i, "x", null);
        }
        List<HelpRequest> open = help.open();
        assertEquals(List.of("topic-0", "topic-1", "topic-2"), open.stream().map(HelpRequest::getTopic).toList());
        assertEquals(Kind.help, open.getFirst().getKind());
        help.done(open.get(1).getId());
        help.done(open.get(1).getId());
        assertEquals(List.of("topic-0", "topic-2"), help.open().stream().map(HelpRequest::getTopic).toList());
        assertThrows(Error.class, () -> help.done(new ObjectId().toHexString()));
        assertThrows(Error.class, () -> help.done("x"));
        assertEquals(List.of("message done " + open.get(1).getId()), bench.mongo.findAll(AdminLogEntry.class).stream()
                .map(line -> line.getAction() + " " + line.getDetail()).toList(), "once, and without what was in it");
    }

    @Test
    void theItemIsShownWithTheMessage () {
        About about = new About("Family Hug", "family-hug", Outcome.DONE, null, 240, new Date());
        when(jobs.about("P1", JOB)).thenReturn(about);
        help.report("P1", JOB, "quality", null);
        help.report("P2", JOB, "quality", null);
        help.ask("P1", "report", "x", OLD);
        help.ask("P1", "help", "x", null);
        assertEquals(Arrays.asList(about, null, null, null), help.open().stream().map(HelpRequest::getAbout).toList());
        assertTrue(bench.mongo.getCollection("help_requests").find().into(new java.util.ArrayList<>()).stream().noneMatch(row -> row.containsKey("about")));
    }
}
