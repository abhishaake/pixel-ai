package com.av.pixel.jobs;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engine.Sent;
import com.av.pixel.engines.Engines;
import com.av.pixel.engines.Finished;
import com.av.pixel.jobs.Job.Attempt;
import com.av.pixel.jobs.Job.Path;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * Messages of a company about finished work. A message never changes what the job does. It only makes a worker look
 * earlier, and it brings back the id of work whose answer got lost.
 */
@Component
@AllArgsConstructor
public class JobMessages implements Finished {

    private final JobStore store;
    private final Engines engines;

    static String address (String base, String provider, String jobKey, String secret) {
        return base + "/api/v2/callbacks/" + provider + "/"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(jobKey.getBytes(StandardCharsets.UTF_8)) + "/" + secret;
    }

    /** @param jobKey as in {@link #address} */
    @Override
    public void finished (String jobKey, String secret, String requestId) {
        Job job = jobKey == null || secret == null || requestId == null ? null : store.find(id(jobKey));
        Attempt attempt = job == null ? null
                : job.getAttempts().stream().filter(one -> secret.equals(one.getSecret())).findFirst().orElse(null);
        if (attempt == null || job.getActive() == null) {
            return;
        }
        if (attempt.getSent() == null) {
            List<Step> steps = attempt.getPath() == Path.BACKUP ? job.getBackup() : job.getNormal();
            Step step = steps.get(attempt.getStep());
            AiModel model = job.getModels().get(step.getModel());
            Engine engine = engines.of(model.getProvider());
            Sent sent = engine == null ? null : engine.find(step.getImages().isEmpty() ? model.getTextEndpoint() : model.getEndpoint(), requestId);
            if (sent != null) {
                store.found(job.getId(), secret, sent);
            }
        }
        // Also when the answer was written while we read
        store.wake(job.getId(), secret, requestId);
    }

    private static String id (String jobKey) {
        try {
            return new String(Base64.getUrlDecoder().decode(jobKey), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // Not encoded. No job has such an id either, unless it is the plain one
            return jobKey;
        }
    }
}
