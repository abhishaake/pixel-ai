package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.util.List;
import java.util.Map;

/** Everything somebody filled in for one effect, or their own idea for one model. The app makes the id, so sending it again cannot make a second item. */
@Data
@Accessors(chain = true)
public class StartJobRequest {

    String id;

    /** Either an effect or a model */
    String effect;

    /** For an own idea. Then the words have one text with the key idea, and the photos are called photo, photo2, photo3. */
    String model;

    String tier;

    /** Id of a shape of the model */
    String shape;

    /** Key of the form and id of the uploaded photo */
    Map<String, String> photos;

    Map<String, String> options;

    @ToString.Exclude
    Map<String, String> words;

    Map<String, Boolean> switches;

    /** The price the app showed */
    Integer credits;

    Boolean free;

    /** With free: two tokens of Apple that name this phone */
    @ToString.Exclude
    List<String> devices;
}
