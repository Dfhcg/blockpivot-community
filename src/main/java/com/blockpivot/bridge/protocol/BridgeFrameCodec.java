package com.blockpivot.bridge.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Objects;

/** Bounded length-prefixed frame codec; transport framing does not depend on any loader. */
public final class BridgeFrameCodec {
    private final int maxFrameBytes;
    public BridgeFrameCodec(int maxFrameBytes){if(maxFrameBytes<256||maxFrameBytes>65536)throw new IllegalArgumentException("Frame limit must be 256..65536");this.maxFrameBytes=maxFrameBytes;}
    public byte[] encode(byte[] payload){Objects.requireNonNull(payload);if(payload.length==0||payload.length>maxFrameBytes)throw new BridgeProtocolException("MESSAGE_TOO_LARGE","Bridge message outside permitted size");ByteBuffer frame=ByteBuffer.allocate(Integer.BYTES+payload.length);frame.putInt(payload.length).put(payload);return frame.array();}
    public byte[] decode(InputStream in)throws IOException{
        Objects.requireNonNull(in);byte[] header=in.readNBytes(Integer.BYTES);if(header.length==0)return null;if(header.length!=Integer.BYTES)throw new BridgeProtocolException("FRAME_TRUNCATED","Incomplete frame header");int length=ByteBuffer.wrap(header).getInt();if(length<1||length>maxFrameBytes)throw new BridgeProtocolException("MESSAGE_TOO_LARGE","Invalid frame length");
        byte[] payload=in.readNBytes(length);if(payload.length!=length)throw new BridgeProtocolException("FRAME_TRUNCATED","Incomplete frame body");return payload;
    }
}
