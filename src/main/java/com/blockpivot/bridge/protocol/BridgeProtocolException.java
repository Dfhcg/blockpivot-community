package com.blockpivot.bridge.protocol;

/** Protocol violation surfaced to the daemon boundary; contains no player or commercial data. */
public final class BridgeProtocolException extends RuntimeException {
    private static final long serialVersionUID=1L;
    private final String code;
    public BridgeProtocolException(String code,String message){super(message);this.code=code;}
    public String code(){return code;}
}
