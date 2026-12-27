package com.ucs.server.model;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountStoreTest {

    @Test
    void loadsStartingHomeVillageFromClasspath() throws IOException {
        AccountStore store = new AccountStore();
        String expected;
        try (InputStream in = getClass().getResourceAsStream("/offlinedata/starting_home_with_obstacles.json")) {
            assertNotNull(in, "starting_home_with_obstacles.json must be packaged as a classpath resource");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertEquals(expected, store.villageJson());
        assertTrue(store.villageJson().startsWith("{\n  \"active_layout\": 0"));
        assertTrue(store.villageJson().contains("\"data\": 1000001"), "Town Hall building entry");
        assertTrue(store.villageJson().contains("\"lvl\": 0"), "clean starter Town Hall is lvl=0 (TH1)");
        assertTrue(store.villageJson().contains("\"data\":8000015"), "starter has the 49 C# obstacles");
    }

    @Test
    void createsStarterAccountWithRequestedIdTokenAndRegion() {
        AccountStore store = new AccountStore();

        Account account = store.login(424_242L, 0L, "token-abc", "ru-RU");

        assertEquals(424_242L, account.userId());
        assertEquals("token-abc", account.userToken());
        assertEquals("RU", account.region());
        assertEquals("NoNameYet", account.name());
        assertEquals(0, account.townHallLevel(), "clean starter Town Hall lvl=0 = displayed TH1");
        assertEquals(1, account.avatarLevel());
        assertEquals(1_000, account.gems());
        assertEquals(10_000, account.gold());
        assertEquals(10_000, account.elixir());
        assertEquals(0, account.darkElixir());
        assertEquals(0, account.tutorialSteps(), "new account starts at the tutorial beginning");
        assertFalse(account.nameChosen());
        assertFalse(account.banned());
        assertSame(account, store.find(424_242L));
        assertEquals(1, store.size());
    }

    @Test
    void generatesTokenForEmptyTokenAndReusesItOnReconnect() {
        AccountStore store = new AccountStore();

        Account first = store.login(0L, 0L, null, "en-US");
        assertEquals(1L, first.userId());
        assertEquals("EN", first.region());
        assertEquals(40, first.userToken().length());

        Account reconnect = store.login(first.userId(), 0L, null, "de-DE");
        assertEquals(first.userId(), reconnect.userId());
        assertEquals(first.userToken(), reconnect.userToken(), "generated token must survive reconnect");
        assertEquals("DE", reconnect.region());

        Account second = store.login(0L, 0L, "", null);
        assertEquals(2L, second.userId());
        assertNotEquals(first.userToken(), second.userToken());
        assertEquals(Account.DEFAULT_REGION, second.region());
        assertEquals(2, store.size());
    }

    @Test
    void usesSeedWhenUserIdIsZero() {
        AccountStore store = new AccountStore();
        Account account = store.login(0L, 0x1234ABCDL, null, "fr-FR");

        assertEquals(0x1234ABCDL, account.userId());
        assertEquals("FR", account.region());
        assertNotNull(account.userToken());
    }

    @Test
    void keepsSuppliedTokenAndUpdatesRegion() {
        AccountStore store = new AccountStore();
        store.login(77L, 0L, "token-1", "ru-RU");
        Account updated = store.login(77L, 0L, "token-2", "en-US");

        assertEquals(77L, updated.userId());
        assertEquals("token-2", updated.userToken());
        assertEquals("EN", updated.region());
        assertEquals(1, store.size());
    }

    @Test
    void normalizesRegionPrefix() {
        assertEquals("RU", AccountStore.normalizeRegion("ru-RU"));
        assertEquals("EN", AccountStore.normalizeRegion("EN"));
        assertEquals("PT", AccountStore.normalizeRegion("pt-br"));
        assertEquals("EN", AccountStore.normalizeRegion(null));
        assertEquals("EN", AccountStore.normalizeRegion("  "));
        assertEquals("EN", AccountStore.normalizeRegion("-RU"));
    }
}
