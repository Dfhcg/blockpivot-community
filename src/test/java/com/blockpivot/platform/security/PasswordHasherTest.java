package com.blockpivot.platform.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    @Test void verifiesOnlyCanonicalSupportedRecords() {
        String encoded=PasswordHasher.hash("correct horse battery staple");
        assertTrue(PasswordHasher.verify("correct horse battery staple",encoded));
        assertFalse(PasswordHasher.verify("wrong password",encoded));
        assertFalse(PasswordHasher.verify("correct horse battery staple",encoded+"="));
        assertFalse(PasswordHasher.verify("correct horse battery staple",encoded.replace("$210000$","$210001$")));
        assertFalse(PasswordHasher.verify("correct horse battery staple","pbkdf2_sha256$210000$AA$AA"));
    }
}
