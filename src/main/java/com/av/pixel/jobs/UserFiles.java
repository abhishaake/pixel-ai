package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.Job.Stage;
import com.av.pixel.photos.PhotoService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** Deletes what belongs to a user: when somebody asks for it, and by itself when it is no longer needed. */
@Component
@Slf4j
@AllArgsConstructor
public class UserFiles {

    private final JobStore store;
    private final PrivateFiles files;
    private final PhotoService photos;
    private final Codes codes;

    /**
     * Every photo, result, word and prompt of this user that no running job needs. What the credits were used for stays.
     *
     * @return false when something is left, so it has to be called again
     */
    public boolean deleteAll (String userCode) {
        boolean all = true;
        for (Job job : store.allOf(userCode)) {
            if (job.getStage() != Stage.ENDED) {
                all = false;
            } else if (job.getDeleted() == null || job.getKeepUntil() != null) {
                all &= isDeleted(job);
            }
        }
        photos.deleteUnused(userCode);
        return all;
    }

    private boolean isDeleted (Job job) {
        try {
            delete(job);
            return true;
        } catch (RuntimeException e) {
            log.error("Job {} could not be deleted yet: {}", job.getId(), e.getClass().getSimpleName());
            return false;
        }
    }

    /** The record goes first. If the rest is interrupted, {@link #tidy} finishes it. */
    void delete (Job job) {
        Job forgotten = store.forget(job.getId());
        if (forgotten == null) {
            throw running();
        }
        deleteFiles(forgotten);
    }

    // fixedRate, because all fixedDelay jobs share one thread here and one that hangs would stop this one too
    @Scheduled(fixedRate = 300_000, initialDelay = 60_000)
    public void tidy () {
        for (Job job : store.outOfDate()) {
            try {
                if (job.getOutcome() == Outcome.UNPAID) {
                    // It never began, but it holds what somebody wrote
                    store.remove(job.getId());
                    continue;
                }
                deleteFiles(job);
            } catch (RuntimeException e) {
                log.error("The files of job {} could not be deleted: {}", job.getId(), e.getClass().getSimpleName());
            }
        }
    }

    /** The result stays until the user deletes it. Then its photos go too, unless another item still needs them. */
    private void deleteFiles (Job job) {
        if (job.getDeleted() != null) {
            Set<String> ids = new HashSet<>(job.getPhotos().values());
            ids.removeAll(store.photosOf(codes.of(job.getUserCode())));
            photos.delete(job.getUserCode(), ids);
        }
        boolean withResult = job.getDeleted() != null || job.getOutcome() != Outcome.DONE;
        Stream<String> keys = job.getMade() == null ? Stream.empty() : job.getMade().values().stream();
        if (withResult) {
            keys = Stream.concat(keys, Stream.of(job.getResultKey(), job.getPosterKey()).filter(Objects::nonNull));
        }
        keys.filter(key -> key.startsWith(PrivateFiles.USER)).forEach(files::delete);
        store.filesGone(job, withResult);
    }

    private static Refusal running () {
        return new Refusal(HttpStatus.CONFLICT, "running", "This is still being made. You can delete it when it is finished.");
    }
}
