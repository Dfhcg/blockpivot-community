package com.blockpivot.platform.security;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;

/**
 * Session CSRF guard prototype for cookie-authenticated admin routes. Current API uses Bearer
 * Authorization headers (not ambient cookies), so CSRF is not exploitable there; this class is
 * ready for a future cookie transport and requires double-submit verification with constant-time
 * comparison.
 */
public final class CsrfTokens {
    private static final SecureRandom RNG=new SecureRandom();
    private static final int BYTES=32;
    public String newToken(){byte[] raw=new byte[BYTES];RNG.nextBytes(raw);try{return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);}finally{java.util.Arrays.fill(raw,(byte)0);}}
    public boolean verify(String expected,String presented){
        if(expected==null||presented==null)return false;
        byte[] a,b;
        try{a=Base64.getUrlDecoder().decode(expected);b=Base64.getUrlDecoder().decode(presented);}catch(RuntimeException e){return false;}
        try{return a.length==BYTES&&java.security.MessageDigest.isEqual(a,b);}finally{java.util.Arrays.fill(a,(byte)0);java.util.Arrays.fill(b,(byte)0);}
    }
}
