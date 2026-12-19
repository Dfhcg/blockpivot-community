package com.blockpivot.platform.http;

import java.util.Objects;

/** Strict JSON parser for flat login bodies only: exactly {"email":"...","password":"..."} shape, no arrays or nesting. */
public final class LoginJson {
    public record Credentials(String email,String password) { }
    public static final int MAX_BODY_BYTES=4096;
    private LoginJson() { }
    /** Returns null for any deviation; never throws for malformed input. */
    public static Credentials parse(byte[] body){
        if(body==null||body.length==0||body.length>MAX_BODY_BYTES)return null;
        String text;
        try{text=new String(body,java.nio.charset.StandardCharsets.UTF_8);}catch(RuntimeException e){return null;}
        Cursor c=new Cursor(text);
        skipWs(c);if(!take(c,'{'))return null;
        String email=null,password=null;boolean seenEmail=false,seenPassword=false;
        skipWs(c);
        if(peek(c)=='}')return null;
        while(true){
            skipWs(c);
            String key=string(c);if(key==null)return null;
            skipWs(c);if(!take(c,':'))return null;skipWs(c);
            String value=string(c);if(value==null)return null;
            if("email".equals(key)&&!seenEmail){email=value;seenEmail=true;}
            else if("password".equals(key)&&!seenPassword){password=value;seenPassword=true;}
            else return null;
            skipWs(c);
            if(peek(c)==','){c.pos++;continue;}
            if(peek(c)=='}'){c.pos++;break;}
            return null;
        }
        skipWs(c);if(c.pos!=text.length())return null;
        if(!seenEmail||!seenPassword||email.isEmpty()||password.isEmpty())return null;
        if(email.length()>320||password.length()>256)return null;
        return new Credentials(email,password);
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
                        try{int cp=Integer.parseInt(hex,16);if(cp<0x20)return null;out.append((char)cp);}catch(RuntimeException e){return null;}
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
