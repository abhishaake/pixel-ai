package com.av.pixel.accounts;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ClientAddressTest {

    private static final String PROXY = "10.0.3.7";

    @Test
    void behindOurProxyTheLastEntryCounts () {
        assertEquals("203.0.113.9", of(PROXY, "203.0.113.9"));
        assertEquals("203.0.113.9", of(PROXY, "1.1.1.1, 8.8.8.8, 203.0.113.9"));
        assertEquals("203.0.113.9", of(PROXY, "1.1.1.1", "203.0.113.9"));
        assertEquals("203.0.113.9", of(PROXY, "203.0.113.9:51234"));
        assertEquals("203.0.113.9", of("fd00::1", "203.0.113.9"));
    }

    @Test
    void whoCallsDirectlyCannotChooseAnAddress () {
        assertEquals("198.51.100.4", of("198.51.100.4", "203.0.113.9"));
        assertEquals("198.51.100.4", of("198.51.100.4"));
        assertEquals("2001:db8:1:2::/64", of("2001:db8:1:2::5", "203.0.113.9"));
    }

    @Test
    void oneIpv6NetworkIsOneAddress () {
        String home = of(PROXY, "2001:db8:1:2:aaaa::1");
        assertEquals("2001:db8:1:2::/64", home);
        assertEquals(home, of(PROXY, "2001:db8:1:2:ffff:1:2:3"));
        assertEquals(home, of(PROXY, "[2001:db8:1:2::9]:443"));
        assertNotEquals(home, of(PROXY, "2001:db8:1:3::1"));
        // An IPv4 address in IPv6 clothes is not one network with all other IPv4 addresses
        assertEquals("203.0.113.9", of(PROXY, "::ffff:203.0.113.9"));
    }

    @Test
    void anIpv6AddressIsInThreeNetworks () {
        assertEquals(List.of("2001:db8:1:2f3::/64", "2001:db8:1:200::/56", "2001:db8:1::/48"), ClientAddress.networks(of(PROXY, "2001:db8:1:2f3::1")));
        assertEquals(List.of("2001:0:0:7::/64", "2001:0:0:0::/56", "2001:0:0::/48"), ClientAddress.networks(of(PROXY, "2001::7:0:0:0:1")));
        assertEquals(List.of("203.0.113.9"), ClientAddress.networks("203.0.113.9"));
        assertEquals(List.of("unknown"), ClientAddress.networks("unknown"));
    }

    @Test
    void whatIsNoAddressIsNotLookedUp () {
        assertEquals(PROXY, of(PROXY, "face.example"));
        assertEquals(PROXY, of(PROXY, "999.1.1.1"));
        assertEquals(PROXY, of(PROXY, "12:zz"));
        assertEquals(PROXY, of(PROXY, ""));
        assertEquals(PROXY, of(PROXY));
        assertEquals("unknown", of("strange", "203.0.113.9"));
    }

    private static String of (String peer, String... forwarded) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        for (String line : forwarded) {
            request.addHeader("X-Forwarded-For", line);
        }
        return ClientAddress.of(request);
    }
}
