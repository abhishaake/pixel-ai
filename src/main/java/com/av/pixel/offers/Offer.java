package com.av.pixel.offers;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * A special offer as the app gets it: the same credits in a cheaper pack. No price, because only the App Store knows it.
 *
 * @param productId the cheaper pack
 * @param instead   the normal one
 * @param until     the end in milliseconds. Never changes for an id
 * @param left      seconds until then, for phones with a wrong clock
 * @param seen      true or left out
 * @param hidden    closed on Home. True or left out
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Offer (String id, String productId, String instead, int credits, long until, long left, Boolean seen, Boolean hidden) {
}
