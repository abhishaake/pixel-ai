package com.av.pixel.help;

import com.av.pixel.content.AdminLog;
import com.av.pixel.credits.Tries;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.help.HelpRequest.Kind;
import com.av.pixel.help.HelpRequest.State;
import com.av.pixel.jobs.JobService;
import com.av.pixel.jobs.Prompt;
import com.av.pixel.library.OldItems;
import com.av.pixel.service.SesEmailService;
import com.mongodb.client.result.UpdateResult;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;

/** Reports and questions. A person reads them, so there are only a few for each user and day. */
@Service
@Slf4j
@AllArgsConstructor
public class HelpService {

    private static final int LONGEST_TOPIC = 60;
    private static final int LONGEST_TEXT = 1000;
    /** Somebody with many guests must not fill our mailbox. The rest is in the list all the same. */
    static final int MAILS_A_DAY = 50;
    private static final int LIST = 100;

    private final MongoTemplate mongoTemplate;
    private final Tries tries;
    private final JobService jobs;
    private final OldItems oldItems;
    private final SesEmailService mail;
    private final AdminLog adminLog;

    /** @param details may be missing */
    public void report (String userCode, String job, String reason, String details) {
        if (isBlank(job)) {
            throw Refusal.form();
        }
        save(userCode, Kind.report, reason, details, job);
    }

    /** @param job may be missing, because what was refused at once never became an item */
    public void ask (String userCode, String topic, String text, String job) {
        if (isBlank(text)) {
            throw Refusal.form();
        }
        save(userCode, Kind.help, topic, text, job);
    }

    private void save (String userCode, Kind kind, String topic, String text, String job) {
        if (isBlank(topic) || !Prompt.fits(topic, LONGEST_TOPIC) || text != null && !Prompt.fits(text, LONGEST_TEXT)) {
            throw Refusal.form();
        }
        if (OldItems.isOld(job)) {
            oldItems.read(userCode, job);
        } else if (job != null) {
            jobs.require(userCode, job);
        }
        if (!tries.help(userCode)) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "You have sent us enough for today. We read everything. Please come back tomorrow.");
        }
        HelpRequest request = mongoTemplate.insert(new HelpRequest().setUserCode(userCode).setKind(kind).setTopic(topic).setText(text).setJob(job)
                .setAt(new Date()).setState(State.open));
        tell(request);
    }

    /** Without the text, because nobody can delete it from a mailbox. */
    private void tell (HelpRequest request) {
        try {
            Date today = Date.from(Instant.now().truncatedTo(ChronoUnit.DAYS));
            if (mongoTemplate.count(Query.query(Criteria.where("at").gte(today)), HelpRequest.class) <= MAILS_A_DAY) {
                mail.sendErrorMail("[HELP] New " + request.getKind() + ", record " + request.getId() + " in help_requests");
            }
        } catch (RuntimeException e) {
            log.error("[CRITICAL] Nobody was told about the help request {}: {}", request.getId(), e.getClass().getSimpleName());
        }
    }

    /** What still waits for an answer, the oldest first. */
    public List<HelpRequest> open () {
        List<HelpRequest> open = mongoTemplate.find(Query.query(Criteria.where("state").is(State.open)).with(Sort.by("at")).limit(LIST), HelpRequest.class);
        open.stream().filter(request -> request.getJob() != null && !OldItems.isOld(request.getJob()))
                .forEach(request -> request.setAbout(jobs.about(request.getUserCode(), request.getJob())));
        return open;
    }

    public void done (String id) {
        UpdateResult result = mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(id)), Update.update("state", State.done), HelpRequest.class);
        if (result.getMatchedCount() == 0) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such request");
        }
        if (result.getModifiedCount() > 0) {
            adminLog.write("message done", id);
        }
    }

    private static boolean isBlank (String text) {
        return text == null || text.isBlank();
    }
}
