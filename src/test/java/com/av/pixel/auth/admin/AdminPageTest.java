package com.av.pixel.auth.admin;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminPageTest {

    static final String[] GOOGLE = {"admin.google-client-id=page-client", "admin.emails=owner@gmail.com, Second@Example.com ,", "admin.page-url=https://api.example.com",
            "google.sign-in.client-ids=app-one,app-two", "content.channel=live"};
    static final String[] LOCAL = {"admin.local-sign-in=true", "content.channel=test", "content.store=folder"};

    static AdminPage page (String[] good, String... changed) {
        MockEnvironment settings = new MockEnvironment();
        for (String[] some : new String[][]{good, changed}) {
            for (String line : some) {
                settings.setProperty(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
            }
        }
        return new AdminPage(settings);
    }

    private static MockHttpServletRequest request (String host, String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v2/admin/content/drafts");
        request.addHeader("Host", host);
        request.addHeader("Origin", origin);
        request.addHeader("X-Admin", "1");
        return request;
    }

    @Test
    void isOffUntilEverythingIsSet () {
        MockHttpServletRequest request = request("api.example.com", "https://api.example.com");
        assertTrue(page(GOOGLE).isOn(request));
        assertFalse(page(new String[0]).isOn(request));
        for (String missing : new String[]{"admin.google-client-id=", "admin.google-client-id= ", "admin.emails=", "admin.emails= , ", "admin.emails=local", "admin.page-url=",
                "admin.page-url=http://api.example.com", "admin.page-url=api.example.com", "admin.page-url=https://api.example.com/admin",
                "admin.page-url=https://a@api.example.com", "admin.page-url=https://", "admin.page-url=https://a b"}) {
            AdminPage page = page(GOOGLE, missing);
            assertFalse(page.isOn(request), missing);
            assertFalse(page.isFromPage(request), missing);
            assertFalse(page.mayEnter("owner@gmail.com"), missing);
        }
    }

    @Test
    void onlyTheListMayEnter () {
        AdminPage page = page(GOOGLE);
        assertTrue(page.mayEnter("owner@gmail.com"));
        assertTrue(page.mayEnter("second@example.com"));
        for (String other : new String[]{"", "local", "key", "other@gmail.com", "owner@gmail.com.example.com"}) {
            assertFalse(page.mayEnter(other), other);
        }
    }

    @Test
    void theOriginMustBeExactlyOurs () {
        AdminPage page = page(GOOGLE, "admin.page-url=https://API.example.com:443/");
        assertTrue(page.isFromPage(request("behind-a-proxy:8080", "https://api.example.com")));
        for (String other : new String[]{"https://api.example.com.evil.com", "http://api.example.com", "https://api.example.com:8443", "null", ""}) {
            assertFalse(page.isFromPage(request("api.example.com", other)), other);
        }
        MockHttpServletRequest without = request("api.example.com", "https://api.example.com");
        without.removeHeader("X-Admin");
        assertFalse(page.isFromPage(without));
        assertTrue(page(GOOGLE, "admin.page-url=https://a.example.com:8443").isFromPage(request("x", "https://a.example.com:8443")));
    }

    @Test
    void thePageNeedsAnIdOfItsOwn () {
        assertThrows(IllegalStateException.class, () -> page(GOOGLE, "admin.google-client-id=app-two"));
    }

    @Test
    void localSignInNeedsATestServerWithAFolder () {
        assertDoesNotThrow(() -> page(LOCAL));
        for (String wrong : new String[]{"content.channel=live", "content.store=s3", "content.store=off", "content.store="}) {
            assertThrows(IllegalStateException.class, () -> page(LOCAL, wrong), wrong);
        }
        assertThrows(IllegalStateException.class, () -> page(new String[]{"admin.local-sign-in=true"}));
    }

    @Test
    void localSignInIsOnlyForThisComputer () {
        AdminPage page = page(LOCAL);
        for (String host : new String[]{"localhost:8099", "127.0.0.1:8099", "localhost"}) {
            assertTrue(page.isOn(request(host, "")), host);
            assertTrue(page.isFromPage(request(host, "http://" + host)), host);
            assertFalse(page.isFromPage(request(host, "http://localhost:1")), host);
            assertFalse(page.isFromPage(request(host, "https://" + host)), host);
        }
        for (String host : new String[]{"api.example.com", "localhost.example.com", "localhost:8099.example.com", "192.168.1.5:8099", ""}) {
            assertFalse(page.isOn(request(host, "http://" + host)), host);
        }
        for (String header : new String[]{"Forwarded", "X-Forwarded-For", "x-forwarded-proto", "X-FORWARDED-HOST"}) {
            MockHttpServletRequest request = request("localhost:8099", "http://localhost:8099");
            request.addHeader(header, "127.0.0.1");
            assertFalse(page.isOn(request), header);
        }
        for (String address : new String[]{"192.168.1.5", "8.8.8.8", "2001:db8::1"}) {
            MockHttpServletRequest request = request("localhost:8099", "http://localhost:8099");
            request.setRemoteAddr(address);
            assertFalse(page.isOn(request), address);
        }
        MockHttpServletRequest six = request("localhost:8099", "http://localhost:8099");
        six.setRemoteAddr("0:0:0:0:0:0:0:1");
        assertTrue(page.isOn(six));

        assertTrue(page.mayEnter("local"));
        assertTrue(page.localCode().matches("[a-z0-9]{12}"), page.localCode());
        assertTrue(page.isLocalCode(" " + page.localCode().toUpperCase() + " "));
        assertFalse(page.isLocalCode(null));
        assertFalse(page.isLocalCode(page(LOCAL).localCode()), "another one after each start");
        assertFalse(page(GOOGLE).isLocalCode(page(GOOGLE).localCode()));
        // A session that began with Google does not open a server that works without it, and the other way round
        assertFalse(page(LOCAL, "admin.emails=owner@gmail.com").mayEnter("owner@gmail.com"));
    }

    @Test
    void testsCostNothingUntilSomebodySetsIt () {
        assertEquals(0, page(GOOGLE).testsPerDayMicros());
        assertEquals(0, page(GOOGLE, "admin.tests-per-day-usd=-3").testsPerDayMicros());
        assertEquals(2_500_000, page(GOOGLE, "admin.tests-per-day-usd=2.5").testsPerDayMicros());
    }
}
