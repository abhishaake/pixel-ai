package com.av.pixel.payments;

/**
 * Two bits that Apple keeps for each phone, also after the app was deleted. The first one says that this phone had its
 * free picture, the second one that somebody used the code of a friend on it. A token names the phone only for a short time and is never kept or logged.
 */
public interface DeviceCheck {

    enum Bit { NEW, USED, UNKNOWN }

    /** False while the free picture is switched off or nobody can answer. */
    boolean isOn ();

    /** @return UNKNOWN when there is no clear answer. Asking again later can help. */
    Bit ask (String token);

    /** Safe to repeat. @return false when it is not sure that the phone is marked */
    boolean mark (String token);

    /** The same as {@link #ask} for the code of a friend. */
    Bit askFriend (String token);

    /** The same as {@link #mark} for the code of a friend. */
    boolean markFriend (String token);
}
