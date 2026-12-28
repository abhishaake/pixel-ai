package com.av.pixel.auth;

import com.av.pixel.mapper.ResponseMapper;
import com.av.pixel.response.base.Response;
import com.mongodb.MongoClientSettings;
import com.mongodb.event.ClusterDescriptionChangedEvent;
import com.mongodb.event.ClusterListener;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.mongo.MongoClientSettingsBuilderCustomizer;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Knows whether the database is there. A request that needs it is refused after a few seconds instead of half a minute:
 * the app gives up before that, and people wait longer than they must. Only requests ask here. Work in the background
 * keeps the patience of the driver, because an item that is being made can wait.
 */
@Component
public class DatabaseWatch implements MongoClientSettingsBuilderCustomizer, ClusterListener {

    /** The 8.0 app and the admin page ask again. So they need not wait until another server of the database takes over, which can take 12 seconds. */
    static final Duration PATIENCE = Duration.ofSeconds(5);
    /** The old apps do not ask again, and somebody who has just paid would see an error. As long as the driver waits. */
    static final Duration FOR_OLD_APPS = Duration.ofSeconds(30);
    private static final long LOOK_AGAIN = 50;

    private final long patience;
    private final long forOldApps;
    /** By System.nanoTime. Null while it is there, and until the driver has said something */
    private volatile Long awaySince;

    public DatabaseWatch () {
        this(PATIENCE, FOR_OLD_APPS);
    }

    DatabaseWatch (Duration patience, Duration forOldApps) {
        this.patience = patience.toNanos();
        this.forOldApps = forOldApps.toNanos();
    }

    @Override
    public void customize (MongoClientSettings.Builder settings) {
        settings.applyToClusterSettings(cluster -> cluster.addClusterListener(this));
    }

    /** The driver looks by itself all the time, and more often while somebody waits for the database. */
    @Override
    public void clusterDescriptionChanged (ClusterDescriptionChangedEvent event) {
        if (event.getNewDescription().hasWritableServer()) {
            awaySince = null;
        } else if (awaySince == null) {
            awaySince = System.nanoTime();
        }
    }

    /** Waits a little when it went away just now. @return false when it has been away for longer */
    boolean isThereFor (HttpServletRequest request) throws InterruptedException {
        long patience = isOfOldApp(request) ? forOldApps : this.patience;
        for (Long since = awaySince; since != null; since = awaySince) {
            if (System.nanoTime() - since >= patience) {
                return false;
            }
            Thread.sleep(LOOK_AGAIN);
        }
        return true;
    }

    private static boolean isOfOldApp (HttpServletRequest request) {
        return request.getRequestURI().startsWith("/api/v1/");
    }

    /**
     * Without a code, so the 8.0 app takes it as "nobody knows" and asks again with the same id. The old apps get what
     * they always got.
     */
    public static ResponseEntity<Response<Object>> refusal (HttpServletRequest request) {
        if (isOfOldApp(request)) {
            return ResponseMapper.response(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase());
        }
        return ResponseMapper.response(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(),
                "Something on our side is not working at the moment. Please try again in a minute.");
    }
}
