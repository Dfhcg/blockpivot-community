package com.blockpivot.platform.signature;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** BP-HMAC-SHA256-V1 request signing and verification per phase 1 section 8. */
public final class HmacSignature {
    public static final String SCHEME = "BP-HMAC-SHA256-V1";
    private static final long MAX_SKEW_SECONDS = 300;
    private static final SecureRandom RNG = new SecureRandom();
    private HmacSignature() { }
    public static String newNonce() { byte[] bytes=new byte[16]; RNG.nextBytes(bytes); try{return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);} finally{java.util.Arrays.fill(bytes,(byte)0);} }

    /** Canonicalizes RFC3986 percent-encoded query components and rejects duplicate logical keys. */
    public static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return "";
        Map<String,String> values=new TreeMap<>();
        for(String pair:rawQuery.split("&",-1)){
            if(pair.isEmpty())throw new IllegalArgumentException("Empty query component");
            int eq=pair.indexOf('=');String key=eq<0?pair:pair.substring(0,eq);String value=eq<0?"":pair.substring(eq+1);
            String ck=encode(decode(key)),cv=encode(decode(value));
            if(ck.isEmpty()||values.put(ck,cv)!=null)throw new IllegalArgumentException("Invalid or duplicate query key");
        }
        List<String> parts=new ArrayList<>();for(var e:values.entrySet())parts.add(e.getKey()+"="+e.getValue());return String.join("&",parts);
    }
    private static String decode(String value){StringBuilder out=new StringBuilder();byte[] bytes=new byte[Math.max(1,value.length()*4)];int count=0;for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c=='+' )throw new IllegalArgumentException("Plus is not canonical query encoding");if(c=='%'){if(i+2>=value.length())throw new IllegalArgumentException("Malformed percent escape");int hi=Character.digit(value.charAt(++i),16),lo=Character.digit(value.charAt(++i),16);if(hi<0||lo<0)throw new IllegalArgumentException("Malformed percent escape");bytes[count++]=(byte)((hi<<4)|lo);}else{if(c>0x7e||c<0x21||c=='&'||c=='=')throw new IllegalArgumentException("Non-canonical query character");bytes[count++]=(byte)c;}}try{java.nio.charset.CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);return decoder.decode(java.nio.ByteBuffer.wrap(bytes,0,count)).toString();}catch(java.nio.charset.CharacterCodingException e){throw new IllegalArgumentException("Invalid UTF-8 query encoding",e);}finally{java.util.Arrays.fill(bytes,(byte)0);}}
    private static String encode(String value){StringBuilder out=new StringBuilder();for(byte raw:value.getBytes(StandardCharsets.UTF_8)){int b=raw&255;char c=(char)b;if((c>='A'&&c<='Z')||(c>='a'&&c<='z')||(c>='0'&&c<='9')||c=='-'||c=='.'||c=='_'||c=='~')out.append(c);else out.append('%').append(Character.toUpperCase(Character.forDigit((b>>>4)&15,16))).append(Character.toUpperCase(Character.forDigit(b&15,16)));}return out.toString();}
    public static String canonicalString(String method,String path,String rawQuery,long timestamp,String nonce,byte[] body,String keyId){if(method==null||!method.matches("[A-Za-z]{1,16}")||path==null||!validCanonicalPath(path)||timestamp<0||nonce==null||!validNonce(nonce)||keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}"))throw new IllegalArgumentException("Invalid signature input");String query=canonicalQuery(rawQuery);return SCHEME+"\n"+method.toUpperCase(Locale.ROOT)+"\n"+path+(query.isEmpty()?"":"?"+query)+"\n"+timestamp+"\n"+nonce+"\n"+sha256Hex(body==null?new byte[0]:body)+"\n"+keyId;}
    private static boolean validCanonicalPath(String p){if(!p.startsWith("/")||p.length()>2048||p.contains("//")||p.indexOf('?')>=0||p.indexOf('#')>=0||p.indexOf('\\')>=0)return false;for(int i=0;i<p.length();i++){char c=p.charAt(i);if(c>0x7e||c<0x21)return false;if(c=='%'){if(i+2>=p.length()||Character.digit(p.charAt(i+1),16)<0||Character.digit(p.charAt(i+2),16)<0)return false;i+=2;}}String decoded=decodePath(p);if(decoded==null)return false;for(String segment:decoded.split("/",-1))if(segment.equals(".")||segment.equals(".."))return false;return true;}
    private static String decodePath(String p){try{return java.net.URLDecoder.decode(p.replace("+","%2B"),StandardCharsets.UTF_8);}catch(IllegalArgumentException e){return null;}}
    private static boolean validNonce(String nonce){try{byte[] raw=Base64.getUrlDecoder().decode(nonce);boolean ok=raw.length==16&&Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(nonce);java.util.Arrays.fill(raw,(byte)0);return ok;}catch(IllegalArgumentException e){return false;}}
    public static String sign(String method,String path,String query,long timestamp,String nonce,byte[] body,String keyId,byte[] secret){if(secret==null||secret.length<32)throw new IllegalArgumentException("Signing secret must be at least 256 bits");return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(canonicalString(method,path,query,timestamp,nonce,body,keyId),secret));}
    public static boolean verify(String method,String path,String query,long timestamp,String nonce,byte[] body,String keyId,String signature,byte[] secret,long now){if(now<0||timestamp<0||Math.abs((double)now-(double)timestamp)>MAX_SKEW_SECONDS||signature==null||signature.length()>128||secret==null||secret.length<32||!validNonce(nonce))return false;byte[] a=null,e=null;try{a=Base64.getUrlDecoder().decode(signature);if(a.length!=32||!Base64.getUrlEncoder().withoutPadding().encodeToString(a).equals(signature))return false;e=hmac(canonicalString(method,path,query,timestamp,nonce,body,keyId),secret);return MessageDigest.isEqual(e,a);}catch(RuntimeException x){return false;}finally{if(a!=null)java.util.Arrays.fill(a,(byte)0);if(e!=null)java.util.Arrays.fill(e,(byte)0);}}
    public static String sha256Hex(byte[] data){try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static byte[] hmac(String text,byte[] secret){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secret,"HmacSHA256"));return m.doFinal(text.getBytes(StandardCharsets.UTF_8));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
}
