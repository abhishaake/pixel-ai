package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.engines.Engine.Sent;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One item somebody asked for. Everything it needs is copied into it, so a Publish in between changes nothing. */
@Data
@Accessors(chain = true)
@Document(collection = "gen_jobs")
public class Job {

    /** Where the work is. Each turn of a worker does one of these and saves. */
    public enum Stage { HOLDING, READY, SENDING, WAITING, COLLECTING, CHECKING, STORING, ENDING, ENDED }

    public enum Outcome { DONE, FAILED, REFUSED, UNPAID }

    public enum Path { NORMAL, BACKUP }

    /** userCode:id of the phone */
    @Id
    private String id;
    private String userCode;
    private String phoneId;
    /** Fingerprint of the request, so one id cannot stand for two wishes */
    private String request;

    private Stage stage;
    /** True until the credits are settled. The database allows one per user. Null afterwards. */
    private Boolean active;
    private Outcome outcome;
    /** For the app: result, later or nothing. What is wrong with a photo is said before a job begins. */
    private String reason;

    private Date due;
    private Date leaseUntil;
    private long turn;
    private int tries;
    /** How often the finished file of this step could not be opened */
    private int badLooks;
    /** How often this server had no place to lay the music under the finished video. Not in tries, where the storage counts */
    private int musicWaits;

    /** Empty for an own idea */
    private String effect;
    /** Only for an own idea: the model somebody chose */
    private String model;
    private String title;
    private String kind;
    private int credits;
    /** The one free picture. Then credits is 0. */
    private boolean free;
    private int contentVersion;
    private String recipe;

    /** Form key and photo id */
    private Map<String, String> photos = new LinkedHashMap<>();
    /** Whether one of these photos shows a face */
    private boolean withFace;
    /** What the effect asks to look at besides the usual, see ContentRules.CHECKS. Null when there is nothing. */
    private List<String> checks;
    /** What the user confirmed before it began. Null when nothing was asked. It stays when the words and photos go. */
    private List<Agreed> agreed;
    /** With all words filled in. Emptied a day after the end, or when the user deletes the item. The same goes for all below up to music. */
    private List<Step> normal = new ArrayList<>();
    private List<Step> backup = new ArrayList<>();
    private Map<String, AiModel> models = new LinkedHashMap<>();
    /** Name and file of private clips of ours. A clip of the user is one of the photos. */
    private Map<String, String> clips = new LinkedHashMap<>();
    /** File of the music that is laid under the finished video, or null */
    private String music;
    private int limitSeconds;

    private Path path;
    /** Counted from 0 */
    private int step;
    private List<Attempt> attempts = new ArrayList<>();
    /** Results of finished steps: step1, step2 and their files. Also step1clip, when the clip of the user was cut for it. */
    private Map<String, String> made = new LinkedHashMap<>();
    /** Day whose limit this job counts for */
    private String spendDay;

    private String resultKey;
    private String posterKey;
    private String resultType;
    private int width;
    private int height;
    private Integer millis;

    private Date created;
    private Date ended;
    private Date seen;
    private Date deleted;
    private Date keepUntil;
    /** Its user still has to be told that it ended. Null when nobody has to do that. */
    private Boolean tell;

    /** What was made: the effect, or the model of an own idea */
    public String what () {
        return effect == null ? "model:" + model : effect;
    }

    /** A short code for an item that did not work: what the company said about the last attempt, or else our own reason. */
    public String whyNot () {
        if (outcome != Outcome.FAILED && outcome != Outcome.REFUSED) {
            return null;
        }
        String code = attempts.isEmpty() ? null : attempts.getLast().getCode();
        return code == null ? reason : code;
    }

    /** A switch that had to be on, with the words that stood beside it. */
    @Data
    @Accessors(chain = true)
    public static class Agreed {
        private String key;
        private String label;
        private Date at;
    }

    @Data
    @Accessors(chain = true)
    public static class Attempt {
        public enum State { SENDING, SENT, LOST, FINISHED, FAILED }

        private Path path;
        private int step;
        private int number;
        private String secret;
        private State state;
        private Sent sent;
        /** Address of the finished file until it is copied */
        private String file;
        private String code;
        private long costMicros;
        private Date sentAt;
    }
}
