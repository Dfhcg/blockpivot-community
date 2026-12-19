package com.blockpivot.platform.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;

/** Prototype verifier. Contract target is bcrypt cost=12; switch before production. */
public final class PasswordHasher {
    private static final SecureRandom RNG=new SecureRandom();private static final int ITERATIONS=210_000,KEY_BITS=256;
    private PasswordHasher(){ }
    public static String hash(String password){Objects.requireNonNull(password);if(password.isEmpty()||password.length()>256)throw new IllegalArgumentException("Invalid password length");byte[] salt=new byte[16];RNG.nextBytes(salt);byte[] verifier=derive(password.toCharArray(),salt);try{return "pbkdf2_sha256$"+ITERATIONS+"$"+Base64.getUrlEncoder().withoutPadding().encodeToString(salt)+"$"+Base64.getUrlEncoder().withoutPadding().encodeToString(verifier);}finally{Arrays.fill(verifier,(byte)0);Arrays.fill(salt,(byte)0);}}
    public static boolean verify(String password,String stored){if(password==null||stored==null||password.isEmpty()||password.length()>256)return false;String[] p=stored.split("\\$",-1);if(p.length!=4||!p[0].equals("pbkdf2_sha256")||!p[1].equals(String.valueOf(ITERATIONS)))return false;byte[] salt=null,expected=null,actual=null;try{salt=Base64.getUrlDecoder().decode(p[2]);expected=Base64.getUrlDecoder().decode(p[3]);if(salt.length!=16||expected.length!=KEY_BITS/8||!canonicalB64(p[2],salt)||!canonicalB64(p[3],expected))return false;actual=derive(password.toCharArray(),salt);return MessageDigest.isEqual(expected,actual);}catch(RuntimeException e){return false;}finally{if(salt!=null)Arrays.fill(salt,(byte)0);if(expected!=null)Arrays.fill(expected,(byte)0);if(actual!=null)Arrays.fill(actual,(byte)0);}}
    private static boolean canonicalB64(String text,byte[] bytes){return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(text);}
    private static byte[] derive(char[] input,byte[] salt){PBEKeySpec spec=new PBEKeySpec(input,salt,ITERATIONS,KEY_BITS);try{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}catch(Exception e){throw new IllegalStateException("Password verifier unavailable",e);}finally{spec.clearPassword();Arrays.fill(input,'\0');}}
}
