package com.blockpivot.platform.signature;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/** Signs response status/body hash/request nonce/server time for signed client projections. */
public final class ResponseSigner {
    private final byte[] secret;
    public ResponseSigner(byte[] secret){if(secret==null||secret.length<32)throw new IllegalArgumentException("Response signing key must be at least 256 bits");this.secret=secret.clone();}
    public String sign(int status,byte[] body,String requestNonce,long serverTime){return Base64.getUrlEncoder().withoutPadding().encodeToString(mac(canonical(status,body,requestNonce,serverTime)));}
    public boolean verify(int status,byte[] body,String requestNonce,long serverTime,String signature){return verify(status,body,requestNonce,serverTime,signature,serverTime);}
    public boolean verify(int status,byte[] body,String requestNonce,long serverTime,String signature,long nowEpochSeconds){if(signature==null||signature.length()>128||nowEpochSeconds<0||Math.abs((double)nowEpochSeconds-(double)serverTime)>300)return false;byte[] actual=null,expected=null;try{actual=Base64.getUrlDecoder().decode(signature);if(actual.length!=32||!Base64.getUrlEncoder().withoutPadding().encodeToString(actual).equals(signature))return false;expected=mac(canonical(status,body,requestNonce,serverTime));return MessageDigest.isEqual(actual,expected);}catch(RuntimeException e){return false;}finally{if(actual!=null)java.util.Arrays.fill(actual,(byte)0);if(expected!=null)java.util.Arrays.fill(expected,(byte)0);}}
    private static String canonical(int status,byte[] body,String nonce,long serverTime){if(status<100||status>599||body==null||body.length>2_000_000||nonce==null||!validNonce(nonce)||serverTime<0)throw new IllegalArgumentException("Invalid response signature input");return "BP-RESPONSE-HMAC-SHA256-V1\n"+status+"\n"+HmacSignature.sha256Hex(body)+"\n"+nonce+"\n"+serverTime;}
    private static boolean validNonce(String nonce){try{byte[] b=Base64.getUrlDecoder().decode(nonce);boolean ok=b.length==16&&Base64.getUrlEncoder().withoutPadding().encodeToString(b).equals(nonce);java.util.Arrays.fill(b,(byte)0);return ok;}catch(IllegalArgumentException e){return false;}}
    /**
     * Whether {@link #sign} can cover this nonce. The canonical form is exactly 16 bytes re-encoded as
     * unpadded base64url, and {@code sign} rejects anything else by design so that a signature input
     * cannot be ambiguous. Callers that accept a nonce from a header must test it with this method first:
     * a rejected {@code sign} call is an unchecked exception, and letting it escape an HTTP handler
     * drops the connection instead of returning a response.
     */
    public static boolean isSignableNonce(String nonce){return nonce!=null&&validNonce(nonce);}
    private byte[] mac(String value){try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
}
