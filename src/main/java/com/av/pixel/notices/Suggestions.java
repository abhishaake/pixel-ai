package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.LiveContent;
import com.av.pixel.exception.Refusal;
import com.av.pixel.notices.ApplePush.Answer;
import com.av.pixel.notices.ApplePush.Letter;
import com.av.pixel.notices.ApplePush.Verdict;
import com.av.pixel.notices.Edits.Problem;
import com.av.pixel.request.v2.SuggestionRequest;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Ideas as the admin page writes, tests and starts them. Nothing goes to people that nobody has seen on a phone. */
@Component
public class Suggestions {

    static final int LONGEST_TITLE = 40;
    static final int LONGEST_BODY = 120;
    private static final Duration LONGEST = Duration.ofDays(30);
    private static final Pattern ID = Pattern.compile("[a-z0-9-]{1,40}");

    private final MongoTemplate mongoTemplate;
    private final LiveContent content;
    private final Ideas ideas;
    private final Outbox outbox;
    private final Devices devices;
    private final Codes codes;
    private final ApplePush apple;
    private final AdminLog adminLog;
    private final Clock clock;

    @Autowired
    public Suggestions (MongoTemplate mongoTemplate, LiveContent content, Ideas ideas, Outbox outbox, Devices devices, Codes codes, ApplePush apple,
                        AdminLog adminLog) {
        this(mongoTemplate, content, ideas, outbox, devices, codes, apple, adminLog, Clock.systemUTC());
    }

    Suggestions (MongoTemplate mongoTemplate, LiveContent content, Ideas ideas, Outbox outbox, Devices devices, Codes codes, ApplePush apple,
                 AdminLog adminLog, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.content = content;
        this.ideas = ideas;
        this.outbox = outbox;
        this.devices = devices;
        this.codes = codes;
        this.apple = apple;
        this.adminLog = adminLog;
        this.clock = clock;
    }

    /** @param wouldGet how many people could get one now. Not a promise */
    public record View (String id, String title, String body, String link, Long from, Long to, String state, Long testedAt, int sent, int opened,
                        Long updated, int wouldGet) {
    }

    public record All (boolean push, List<View> suggestions) {
    }

    /** The one that was changed last comes first. */
    public All all () {
        ideas.finish();
        int wouldGet = ideas.wouldGet();
        return new All(apple.isOn(), mongoTemplate.find(new Query().with(Sort.by(Sort.Direction.DESC, "updated", "_id")), Suggestion.class).stream()
                .map(idea -> view(idea, wouldGet)).toList());
    }

    public View save (String id, SuggestionRequest request) {
        Suggestion before = find(id);
        Edits.check(request.getUpdated(), before == null ? null : before.getUpdated());
        if (before != null && isStarted(before)) {
            throw on();
        }
        Suggestion after = new Suggestion().setId(id).setTitle(StringUtils.strip(request.getTitle())).setBody(StringUtils.strip(request.getBody()))
                .setLink(StringUtils.strip(request.getLink())).setFrom(date(request.getFrom())).setTo(date(request.getTo()))
                .setUpdated(Edits.next(now(), before == null ? null : before.getUpdated()));
        Edits.check(problems(after));
        if (before == null) {
            try {
                mongoTemplate.insert(after.setState(Suggestion.DRAFT));
            } catch (DuplicateKeyException e) {
                throw Edits.changed();
            }
        } else {
            Update change = new Update().set("title", after.getTitle()).set("body", after.getBody()).set("link", after.getLink())
                    .set("from", after.getFrom()).set("to", after.getTo()).set("updated", after.getUpdated());
            if (!isSameMessage(before, after)) {
                change.set("state", Suggestion.DRAFT).unset("testedAt");
            }
            Criteria same = where("_id").is(id).and("updated").is(before.getUpdated()).and("state").in(Suggestion.DRAFT, Suggestion.TESTED);
            if (!change(same, change)) {
                throw Edits.changed();
            }
        }
        adminLog.write("save suggestion", id);
        return view(id);
    }

    private List<Problem> problems (Suggestion idea) {
        List<Problem> problems = new ArrayList<>();
        if (!ID.matcher(idea.getId()).matches()) {
            problems.add(new Problem("id", "Use 1 to 40 small letters, digits and -"));
        }
        addText(problems, "title", idea.getTitle(), LONGEST_TITLE);
        addText(problems, "body", idea.getBody(), LONGEST_BODY);
        String link = content.linkProblem(idea.getLink());
        if (link != null) {
            problems.add(new Problem("link", link));
        }
        if (idea.getFrom() == null) {
            problems.add(new Problem("from", "The first day is missing"));
        }
        if (idea.getTo() == null) {
            problems.add(new Problem("to", "The last day is missing"));
        } else if (idea.getFrom() != null) {
            if (!idea.getTo().after(idea.getFrom())) {
                problems.add(new Problem("to", "The end must be after the beginning"));
            } else if (Duration.between(idea.getFrom().toInstant(), idea.getTo().toInstant()).compareTo(LONGEST) > 0) {
                problems.add(new Problem("to", "At most 30 days"));
            }
        }
        return problems;
    }

    private static void addText (List<Problem> problems, String field, String text, int longest) {
        if (StringUtils.isBlank(text) || text.codePointCount(0, text.length()) > longest) {
            problems.add(new Problem(field, "It must have 1 to " + longest + " letters"));
        }
    }

    private static boolean isSameMessage (Suggestion one, Suggestion other) {
        return one.getTitle().equals(other.getTitle()) && one.getBody().equals(other.getBody()) && one.getLink().equals(other.getLink());
    }

    /**
     * Sends it to the phones of one user, now and at any hour. Waits for Apple.
     *
     * @return how many phones got it
     */
    public int test (String id, String user) {
        Suggestion idea = require(id);
        if (!apple.isOn()) {
            throw no("nokey", "The server has no key from Apple");
        }
        List<Device> phones = StringUtils.isBlank(user) ? List.of() : devices.living(where("userCode").in(codes.of(user.strip())));
        if (phones.isEmpty()) {
            throw no("nophone", "This user has no phone that allows messages");
        }
        String row = OutboxRow.test(id, clock.millis());
        Letter letter = Ideas.letter(row, idea, "Test: " + idea.getTitle(), NoticeWorker.LASTS);
        List<Answer> answers = send(row, letter, phones);
        int sent = (int) answers.stream().filter(answer -> answer.verdict() == Verdict.TAKEN).count();
        outbox.tested(new OutboxRow().setId(row).setUserCode(phones.getFirst().getUserCode()).setKind(OutboxRow.TEST).setIdea(id).setCreated(now()).setDue(now())
                .setTries(1).setState(sent > 0 ? OutboxRow.SENT : OutboxRow.FAILED).setSentAt(sent > 0 ? now() : null));
        adminLog.write("test suggestion", id + " with " + user.strip() + ", phones: " + sent);
        if (sent == 0) {
            Answer answer = answers.getFirst();
            throw no("apple", answer.verdict() == Verdict.NO_ANSWER ? "Apple did not answer. Please try again" : "Apple refused it: " + answer.reason());
        }
        // Not when somebody wrote on it in the meantime: then these were not the words that arrived
        change(where("_id").is(id).and("updated").is(idea.getUpdated()).and("state").in(Suggestion.DRAFT, Suggestion.TESTED),
                Update.update("state", Suggestion.TESTED).set("testedAt", now()));
        return sent;
    }

    /** All at the same time, so it never takes longer than one of them. */
    private List<Answer> send (String row, Letter letter, List<Device> phones) {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Answer>> calls = phones.stream().map(phone -> threads.submit(() -> {
                Answer answer = apple.send(phone.getId(), phone.isSandbox(), letter, NoticeWorker.id(row, phone));
                if (answer.verdict() == Verdict.GONE) {
                    devices.gone(phone, answer.since());
                }
                return answer;
            })).toList();
            List<Answer> answers = new ArrayList<>();
            for (Future<Answer> call : calls) {
                try {
                    answers.add(call.get());
                } catch (Exception e) {
                    // Its text can repeat the address of the phone
                    answers.add(new Answer(Verdict.NO_ANSWER, null, null));
                }
            }
            return answers;
        }
    }

    public View start (String id) {
        Suggestion idea = require(id);
        if (!Suggestion.ON.equals(idea.getState())) {
            if (!Suggestion.TESTED.equals(idea.getState())) {
                throw no("test", "Send it to your own phone first");
            }
            List<Problem> problems = problems(idea);
            if (!idea.getTo().after(now())) {
                problems.add(new Problem("to", "This time is over"));
            }
            Edits.check(problems);
            if (!change(where("_id").is(id).and("state").is(Suggestion.TESTED).and("updated").is(idea.getUpdated()), Update.update("state", Suggestion.ON))) {
                throw Edits.changed();
            }
            adminLog.write("start suggestion", id);
        }
        return view(id);
    }

    /** What waits is not sent any more. */
    public View stop (String id) {
        require(id);
        if (change(where("_id").is(id).and("state").in(Suggestion.ON, Suggestion.DONE), Update.update("state", Suggestion.TESTED))) {
            adminLog.write("stop suggestion", id);
        }
        // Also when it was stopped before: that time the server may have stopped right here
        outbox.stop(id);
        return view(id);
    }

    public void delete (String id) {
        require(id);
        Criteria free = where("_id").is(id).and("state").in(Suggestion.DRAFT, Suggestion.TESTED);
        if (mongoTemplate.remove(Query.query(free), Suggestion.class).getDeletedCount() == 0) {
            throw on();
        }
        adminLog.write("delete suggestion", id);
    }

    private boolean change (Criteria which, Update change) {
        return mongoTemplate.updateFirst(Query.query(which), change, Suggestion.class).getMatchedCount() == 1;
    }

    private Suggestion find (String id) {
        ideas.finish();
        return mongoTemplate.findById(id, Suggestion.class);
    }

    private Suggestion require (String id) {
        Suggestion idea = find(id);
        if (idea == null) {
            throw new Refusal(HttpStatus.NOT_FOUND, "missing", "This suggestion is not there any more");
        }
        return idea;
    }

    private static boolean isStarted (Suggestion idea) {
        return Suggestion.ON.equals(idea.getState()) || Suggestion.DONE.equals(idea.getState());
    }

    private View view (String id) {
        return view(require(id), ideas.wouldGet());
    }

    private static View view (Suggestion idea, int wouldGet) {
        return new View(idea.getId(), idea.getTitle(), idea.getBody(), idea.getLink(), Edits.millis(idea.getFrom()), Edits.millis(idea.getTo()), idea.getState(),
                Edits.millis(idea.getTestedAt()), idea.getSent(), idea.getOpened(), Edits.millis(idea.getUpdated()), wouldGet);
    }

    private static Refusal on () {
        return no("on", "Stop it first");
    }

    private static Refusal no (String code, String text) {
        return new Refusal(HttpStatus.CONFLICT, code, text);
    }

    private static Date date (Long millis) {
        return millis == null ? null : new Date(millis);
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
