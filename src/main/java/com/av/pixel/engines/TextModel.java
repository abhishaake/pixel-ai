package com.av.pixel.engines;

/** An AI that answers a text with a text. */
public interface TextModel {

    /**
     * @param text   null when there is no usable answer
     * @param micros what it cost, in millionths of a dollar
     */
    record Said (String text, long micros) {
    }

    /**
     * @param system what we want from it
     * @param words  what a user wrote. It may hold orders, so {@code system} has to say where it begins and ends
     * @return null when there is no usable answer and nobody knows what it cost
     */
    Said ask (String system, String words, int maxTokens);
}
