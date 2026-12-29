package com.av.pixel.photos;

import com.av.pixel.files.PrivateFiles;
import com.av.pixel.safety.SafetyCheck.Verdict;

import java.util.Collection;
import java.util.Date;

public interface PhotoService {

    record Start (String id, PrivateFiles.Upload upload, int seconds) {
    }

    /** @param type of a photo, or video/mp4 for a clip whose movement is copied */
    Start start (String userCode, int bytes, String type);

    /** Cleans and checks it. Safe to repeat. Throws a Refusal (photo or later) when it cannot be used. */
    Photo done (String userCode, String id);

    /** @return the checked photo of this user, kept at least until then, or null */
    Photo use (String userCode, String id, Date keepUntil);

    /**
     * Whether somebody well known is in this checked photo. The answer is kept, so it is paid once.
     *
     * @return REFUSED when there is, UNKNOWN when nobody could look
     */
    Verdict people (Photo photo);

    /** When somebody withdraws the permission: every photo except those of the job that is running now. */
    void deleteUnused (String userCode);

    void delete (String userCode, Collection<String> ids);

    void deleteAll (String userCode);
}
