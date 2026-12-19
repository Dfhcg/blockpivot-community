package com.blockpivot.platform.cards;

import org.junit.jupiter.api.Test;
import java.util.HashSet;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class CardCodeTest {
    @Test void generatesNormalizesAndHashesCardCodes() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            String code = CardCode.generate();
            assertTrue(code.matches("[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}"));
            assertTrue(seen.add(CardCode.normalize(code)));
            assertEquals(24, CardCode.normalize(code).length());
            assertEquals(code, CardCode.normalize(code).replaceAll("(.{6})(.{6})(.{6})(.{6})", "$1-$2-$3-$4"));
        }
        assertThrows(IllegalArgumentException.class, () -> CardCode.normalize("IIIIII-IIIIII-IIIIII-IIIIII"));
        assertThrows(IllegalArgumentException.class, () -> CardCode.normalize("AAAAAA--AAAAAA-AAAAAA-AAAAAA"));
        assertThrows(IllegalArgumentException.class, () -> CardCode.normalize("AAAAAA-AAAAAA-AAAAAA-AAAAA"));
        assertThrows(IllegalArgumentException.class, () -> CardCode.normalize("short"));
        byte[] salt = new byte[16]; byte[] key = new byte[32];
        String n = CardCode.generate();
        assertEquals(32, CardCode.secretHash(n, salt).length);
        assertEquals(CardCode.cardLookupHex(n, key), CardCode.cardLookupHex(n, key));
        assertThrows(IllegalArgumentException.class, () -> CardCode.secretHash(n, new byte[15]));
        assertThrows(IllegalArgumentException.class, () -> CardCode.lookupDigest(n, new byte[31]));
    }
}
