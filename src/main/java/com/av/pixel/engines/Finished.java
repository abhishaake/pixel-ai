package com.av.pixel.engines;

/** Told when a company says that it finished something. Whoever implements it finds the job. */
public interface Finished {

    /**
     * Comes twice, late or never. It must be quick.
     *
     * @param jobKey    as in the address: the job id in URL-safe Base64
     * @param secret    of one attempt. The caller did not compare it with anything
     * @param requestId the name the company gave to the work
     */
    void finished (String jobKey, String secret, String requestId);
}
