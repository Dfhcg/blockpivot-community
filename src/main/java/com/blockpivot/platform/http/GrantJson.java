package com.blockpivot.platform.http;

import java.util.Objects;
import java.util.UUID;

/** Strict JSON parser for grant bodies: exactly {"targetAccountId":"...","role":"...","siteId":"...","expiresAtEpochSeconds":N} (expiresAt optional). */
public final class GrantJson {
    public record Request(UUID targetAccountId,String role,UUID siteId,Long expiresAtEpochSeconds) { }
    public record RevokeRequest(UUID grantId,UUID siteId) { }
    public static final int MAX_BODY_BYTES=2048;
    private static final String[] ROLES={"SITE_ADMIN","SITE_OPERATOR","SITE_VIEWER","SITE_SERVICE"};
    private GrantJson() { }
    /** Returns null for any deviation; never throws for malformed input. */
    public static Request parse(byte[] body){
        if(body==null||body.length==0||body.length>MAX_BODY_BYTES)return null;
        String text;
        try{text=new String(body,java.nio.charset.StandardCharsets.UTF_8);}catch(RuntimeException e){return null;}
        Cursor c=new Cursor(text);
        skipWs(c);if(!take(c,'{'))return null;
        String target=null,role=null,site=null;Long expiresAt=null;boolean seenTarget=false,seenRole=false,seenSite=false,seenExpires=false;
        skipWs(c);
        if(peek(c)=='}')return null;
        while(true){
            skipWs(c);
            String key=string(c);if(key==null)return null;
            skipWs(c);if(!take(c,':'))return null;skipWs(c);
            switch(key){
                case "targetAccountId":if(seenTarget)return null;target=string(c);seenTarget=target!=null;if(!seenTarget)return null;break;
                case "role":if(seenRole)return null;role=string(c);seenRole=role!=null;if(!seenRole)return null;break;
                case "siteId":if(seenSite)return null;site=string(c);seenSite=site!=null;if(!seenSite)return null;break;
                case "expiresAtEpochSeconds":
                    if(seenExpires)return null;
                    skipWs(c);
                    if(peek(c)=='-'||!Character.isDigit(peek(c)))return null;
                    long value=0;
                    try{while(c.pos<c.text.length()&&Character.isDigit(c.text.charAt(c.pos))){value=Math.addExact(Math.multiplyExact(value,10),c.text.charAt(c.pos)-'0');c.pos++;}}catch(ArithmeticException overflow){return null;}
                    expiresAt=value;seenExpires=true;
                    break;
                default:return null;
            }
            skipWs(c);
            if(peek(c)==','){c.pos++;continue;}
            if(peek(c)=='}'){c.pos++;break;}
            return null;
        }
        skipWs(c);if(c.pos!=text.length())return null;
        if(!seenTarget||!seenRole||!seenSite)return null;
        boolean roleOk=false;
        for(String candidate:ROLES)if(candidate.equals(role))roleOk=true;
        if(!roleOk)return null;
        UUID targetId,siteId;
        try{targetId=UUID.fromString(target);siteId=UUID.fromString(site);}catch(RuntimeException e){return null;}
        return new Request(targetId,role,siteId,expiresAt);
    }
    public static RevokeRequest parseRevoke(byte[] body){
        if(body==null||body.length==0||body.length>MAX_BODY_BYTES)return null;
        String text;
        try{text=new String(body,java.nio.charset.StandardCharsets.UTF_8);}catch(RuntimeException e){return null;}
        Cursor c=new Cursor(text);
        skipWs(c);if(!take(c,'{'))return null;
        String grantId=null,siteId=null;boolean seenGrant=false,seenSite=false;
        skipWs(c);if(peek(c)=='}')return null;
        while(true){
            skipWs(c);
            String key=string(c);if(key==null)return null;
            skipWs(c);if(!take(c,':'))return null;skipWs(c);
            switch(key){
                case "grantId":if(seenGrant)return null;grantId=string(c);seenGrant=grantId!=null;if(!seenGrant)return null;break;
                case "siteId":if(seenSite)return null;siteId=string(c);seenSite=siteId!=null;if(!seenSite)return null;break;
                default:return null;
            }
            skipWs(c);
            if(peek(c)==','){c.pos++;continue;}
            if(peek(c)=='}'){c.pos++;break;}
            return null;
        }
        skipWs(c);if(c.pos!=text.length())return null;
        if(!seenGrant||!seenSite)return null;
        try{return new RevokeRequest(UUID.fromString(grantId),UUID.fromString(siteId));}catch(RuntimeException e){return null;}
    }
    private static void skipWs(Cursor c){while(c.pos<c.text.length()){char ch=c.text.charAt(c.pos);if(ch!=' '&&ch!='\t'&&ch!='\n'&&ch!='\r')break;c.pos++;}}
    private static boolean take(Cursor c,char expected){if(c.pos<c.text.length()&&c.text.charAt(c.pos)==expected){c.pos++;return true;}return false;}
    private static char peek(Cursor c){return c.pos<c.text.length()?c.text.charAt(c.pos):'\0';}
    private static String string(Cursor c){
        if(!take(c,'"'))return null;
        StringBuilder out=new StringBuilder();
        while(c.pos<c.text.length()){
            char ch=c.text.charAt(c.pos++);
            if(ch=='"')return out.toString();
            if(ch=='\\'){
                if(c.pos>=c.text.length())return null;
                char esc=c.text.charAt(c.pos++);
                switch(esc){
                    case '"':case '\\':case '/':out.append(esc);break;
                    case 'b':out.append('\b');break;case 'f':out.append('\f');break;
                    case 'n':out.append('\n');break;case 'r':out.append('\r');break;case 't':out.append('\t');break;
                    case 'u':
                        if(c.pos+4>c.text.length())return null;
                        String hex=c.text.substring(c.pos,c.pos+4);c.pos+=4;
                        try{out.append((char)Integer.parseInt(hex,16));}catch(RuntimeException e){return null;}
                        break;
                    default:return null;
                }
            }else if(ch<0x20)return null;
            else out.append(ch);
        }
        return null;
    }
    private static final class Cursor { final String text;int pos;Cursor(String text){this.text=Objects.requireNonNull(text);} }
}
