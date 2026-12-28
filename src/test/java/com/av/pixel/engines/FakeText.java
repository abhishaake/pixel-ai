package com.av.pixel.engines;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** A text model on this computer. It costs nothing and remembers what it was asked. */
public class FakeText implements TextModel {

    public record Asked (String system, String words, int maxTokens) {
    }

    public final List<Asked> asked = new ArrayList<>();
    /** What it says next, one each. Afterwards {@link #always} */
    public final Deque<Said> next = new ArrayDeque<>();
    public Said always = new Said("A happy golden dog rides a small wave.", 130);

    @Override
    public synchronized Said ask (String system, String words, int maxTokens) {
        asked.add(new Asked(system, words, maxTokens));
        return next.isEmpty() ? always : next.poll();
    }
}
