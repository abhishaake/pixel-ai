package com.av.pixel.payments;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Plays Apple on our own computers. The part of a token before the first dot names the phone. Forgets all at a restart. */
class StandInDeviceCheck implements DeviceCheck {

    private final Set<String> marked = ConcurrentHashMap.newKeySet();
    private final Set<String> friends = ConcurrentHashMap.newKeySet();

    @Override
    public boolean isOn () {
        return true;
    }

    @Override
    public Bit ask (String token) {
        return marked.contains(phone(token)) ? Bit.USED : Bit.NEW;
    }

    @Override
    public boolean mark (String token) {
        marked.add(phone(token));
        return true;
    }

    @Override
    public Bit askFriend (String token) {
        return friends.contains(phone(token)) ? Bit.USED : Bit.NEW;
    }

    @Override
    public boolean markFriend (String token) {
        friends.add(phone(token));
        return true;
    }

    private static String phone (String token) {
        return token.split("\\.", 2)[0];
    }
}
