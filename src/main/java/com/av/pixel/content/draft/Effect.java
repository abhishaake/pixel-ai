package com.av.pixel.content.draft;

import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** One effect as we edit it. Phones only get the public part, see {@code ContentBuilder}. The recipe never leaves the server. */
@Data
@Accessors(chain = true)
@Document(collection = "effects")
public class Effect {

    @Id
    private String id;

    /** False while it is being written. Only ready effects are published. */
    private boolean ready;

    /** Lower numbers come first inside a group. */
    private int order;

    private String title;
    private String line;
    private String group;

    /** video or image */
    private String kind;

    /** Price of the normal choice. A form option can have its own price. */
    private int credits;

    /** Length of a video. Empty for pictures. */
    private Integer seconds;

    /** music, sound or nothing */
    private String sound;

    private boolean adultsOnly;

    /** What the server looks at besides the usual, see {@code ContentRules.CHECKS}. Null when there is nothing. Phones do not get it. */
    private List<String> checks;

    /** The picture from before shows exactly the same scene as the result, so the app can wipe from one to the other. */
    private boolean sameFrame;

    /** The free picture of a new user can be spent here. Needs {@link Recipe#getFree()}. */
    private boolean free;

    /** Only for a picture: the app offers no video of the finished one. */
    private boolean still;

    /** Id of a season in {@link HomeLayout}. The app shows the effect only then. Null means always. */
    private String season;

    private List<String> search = new ArrayList<>();
    private List<FormPiece> form = new ArrayList<>();
    private Recipe recipe;

    /** Set by the server when a person approved a real result made with exactly this recipe. */
    private String testedRecipe;
    private Date testedAt;
    private Date updated;
}
