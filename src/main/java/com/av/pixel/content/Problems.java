package com.av.pixel.content;

import java.util.ArrayList;
import java.util.List;

/** What a check found. Errors stop a Publish, warnings do not. Written for the person at the admin page. */
public class Problems {

    /**
     * @param where begins with one of: Effect ID, Model ID, Festival ID, Section ID, Group NAME, Pack ID, Home, Credits page,
     *              Links. After a comma it can say more. The admin page finds the field with it
     */
    public record Problem (boolean error, String where, String what) {

        String sentence () {
            return where + ": " + what;
        }
    }

    private final List<Problem> all = new ArrayList<>();

    public void error (String where, String what) {
        all.add(new Problem(true, where, what));
    }

    public void warn (String where, String what) {
        all.add(new Problem(false, where, what));
    }

    public void errorIf (boolean wrong, String where, String what) {
        if (wrong) {
            error(where, what);
        }
    }

    public List<Problem> getAll () {
        return List.copyOf(all);
    }

    public List<String> getErrors () {
        return all.stream().filter(Problem::error).map(Problem::sentence).toList();
    }

    public List<String> getWarnings () {
        return all.stream().filter(problem -> !problem.error()).map(Problem::sentence).toList();
    }

    public boolean isFine () {
        return all.stream().noneMatch(Problem::error);
    }
}
