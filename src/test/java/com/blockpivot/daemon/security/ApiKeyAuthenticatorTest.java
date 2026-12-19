package com.blockpivot.daemon.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiKeyAuthenticatorTest {
    @Test void acceptsOnlyConfiguredKey(){String key=ApiKeyAuthenticator.generateKey();var stored=ApiKeyAuthenticator.createStored(key);var verifier=ApiKeyAuthenticator.fromStoredVerifier(stored.saltHex(),stored.verifierHex());assertTrue(verifier.authenticate(key));assertFalse(verifier.authenticate(key+"x"));assertFalse(verifier.authenticate(null));}
    @Test void persistedVerifierUsesIndependentRandomSalt(){var a=ApiKeyAuthenticator.createStored("same-secret");var b=ApiKeyAuthenticator.createStored("same-secret");assertNotEquals(a.saltHex(),b.saltHex());assertNotEquals(a.verifierHex(),b.verifierHex());assertTrue(ApiKeyAuthenticator.fromStoredVerifier(a.saltHex(),a.verifierHex()).authenticate("same-secret"));}
    @Test void generatedKeysAreUniqueAndBase64Url(){var keys=new java.util.HashSet<String>();for(int i=0;i<2000;i++){String key=ApiKeyAuthenticator.generateKey();assertTrue(key.matches("[A-Za-z0-9_-]{43}"));keys.add(key);}assertEquals(2000,keys.size());}
    @Test void rejectsOversizedKeysAndInvalidSalt(){assertThrows(IllegalArgumentException.class,()->new ApiKeyAuthenticator("x".repeat(513),new byte[16]));assertThrows(IllegalArgumentException.class,()->new ApiKeyAuthenticator("valid",new byte[15]));assertFalse(new ApiKeyAuthenticator("valid",new byte[16]).authenticate("x".repeat(513)));}
}
