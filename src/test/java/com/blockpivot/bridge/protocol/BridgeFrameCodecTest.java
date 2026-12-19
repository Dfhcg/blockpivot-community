package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import static org.junit.jupiter.api.Assertions.*;

class BridgeFrameCodecTest {
    @Test void roundTripsFramesAndHandlesEof()throws Exception{var codec=new BridgeFrameCodec(1024);byte[] payload="hello".getBytes(java.nio.charset.StandardCharsets.UTF_8);byte[] frame=codec.encode(payload);assertArrayEquals(payload,codec.decode(new ByteArrayInputStream(frame)));assertNull(codec.decode(new ByteArrayInputStream(new byte[0])));}
    @Test void rejectsOversizeAndTruncatedFrames(){var codec=new BridgeFrameCodec(256);assertThrows(BridgeProtocolException.class,()->codec.encode(new byte[257]));assertThrows(BridgeProtocolException.class,()->codec.decode(new ByteArrayInputStream(ByteBuffer.allocate(4).putInt(257).array())));assertThrows(BridgeProtocolException.class,()->codec.decode(new ByteArrayInputStream(new byte[]{0,0})));}
}
