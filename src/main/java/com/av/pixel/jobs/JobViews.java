package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Path;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.notices.Notices;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A job as the app gets it. Every field is named here on purpose: prompts, companies and costs must never appear. */
@Component
@AllArgsConstructor
public class JobViews {

    private static final Duration LINK = Duration.ofHours(1);
    private static final int LOOK_AT = 20;
    private static final long KEEP_USUAL = Duration.ofMinutes(10).toMillis();

    private final JobStore store;
    private final PrivateFiles files;
    private final PhotoService photos;
    private final Notices notices;
    private final Map<String, Usual> usual = new ConcurrentHashMap<>();

    private record Usual (long seconds, Date until) {
    }

    Map<String, Object> of (Job job) {
        return view(job, false);
    }

    /** For the Library: without the photos, and of the result only the poster. */
    Map<String, Object> inList (Job job) {
        return view(job, true);
    }

    private Map<String, Object> view (Job job, boolean inList) {
        Map<String, Object> view = new LinkedHashMap<>();
        String state = state(job);
        view.put("id", job.getPhoneId());
        view.put("state", state);
        putIfThere(view, "reason", job.getReason());
        putIfThere(view, "effect", job.getEffect());
        putIfThere(view, "model", job.getModel());
        view.put("title", job.getTitle());
        view.put("kind", job.getKind());
        view.put("credits", job.getCredits());
        view.put("free", job.isFree());
        view.put("step", step(job));
        Date until = job.getEnded() == null ? store.now() : job.getEnded();
        view.put("elapsed", Math.max(0, (until.getTime() - job.getCreated().getTime()) / 1000));
        view.put("usual", usual(job));
        view.put("created", job.getCreated().getTime());
        view.put("seen", job.getSeen() != null);
        if (!inList) {
            view.put("photos", photos(job));
            if (job.getStage() != Stage.ENDED && notices.tellsJobs()) {
                view.put("tells", true);
            }
        }
        if (state.equals("done")) {
            view.put("result", result(job, inList));
        }
        return view;
    }

    /** 0 to 2, also for the lock screen. */
    public static int step (Job job) {
        return switch (state(job)) {
            case "checking" -> 0;
            case "creating" -> 1;
            case "saving", "done" -> 2;
            default -> job.getAttempts().isEmpty() ? 0 : 1;
        };
    }

    /** It is done when the credits are settled. Before that the user could not start another one. */
    private static String state (Job job) {
        if (job.getStage() == Stage.ENDED) {
            return switch (job.getOutcome()) {
                case DONE -> "done";
                case REFUSED -> "refused";
                case FAILED, UNPAID -> "failed";
            };
        }
        int steps = (job.getPath() == Path.BACKUP ? job.getBackup() : job.getNormal()).size();
        return switch (job.getStage()) {
            case HOLDING, READY -> job.getAttempts().isEmpty() ? "checking" : "creating";
            case COLLECTING, CHECKING, STORING -> job.getStep() == steps - 1 ? "saving" : "creating";
            case ENDING -> job.getOutcome() == Outcome.DONE ? "saving" : "creating";
            default -> "creating";
        };
    }

    private Map<String, Object> result (Job job, boolean inList) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!inList) {
            result.put("url", files.link(job.getResultKey(), LINK));
        }
        result.put("poster", files.link(job.getPosterKey(), LINK));
        result.put("width", job.getWidth());
        result.put("height", job.getHeight());
        putIfThere(result, "seconds", job.getMillis() == null ? null : Math.round(job.getMillis() / 1000.0));
        result.put("expires", store.in(LINK).getTime());
        return result;
    }

    private List<String> photos (Job job) {
        List<String> links = new ArrayList<>();
        for (String id : job.getPhotos().values()) {
            // Looking at it does not make it stay longer
            Photo photo = photos.use(job.getUserCode(), id, job.getCreated());
            if (photo != null && photo.getSmallKey() != null) {
                links.add(files.link(photo.getSmallKey(), LINK));
            }
        }
        return links;
    }

    /** Seconds: the middle of the last ones of this kind, or a guess while there are too few. */
    private long usual (Job job) {
        Usual known = usual.get(job.what());
        if (known == null || known.until().before(store.now())) {
            List<Long> last = store.lastDone(job, LOOK_AT).stream()
                    .map(done -> (done.getEnded().getTime() - done.getCreated().getTime()) / 1000).sorted().toList();
            known = new Usual(last.size() < 3 ? guess(job) : last.get(last.size() / 2), new Date(store.now().getTime() + KEEP_USUAL));
            // An old job has no steps any more, so a guess from it is worth nothing for others
            if (last.size() >= 3 || !job.getNormal().isEmpty()) {
                usual.put(job.what(), known);
            }
        }
        return known.seconds();
    }

    private static long guess (Job job) {
        long seconds = 10;
        for (Step step : job.getNormal()) {
            AiModel model = job.getModels().get(step.getModel());
            seconds += !"video".equals(model.getKind()) ? 20 : step.getClip() == null ? 40 : 120;
        }
        return seconds;
    }

    private static void putIfThere (Map<String, Object> view, String name, Object value) {
        if (value != null) {
            view.put(name, value);
        }
    }
}
