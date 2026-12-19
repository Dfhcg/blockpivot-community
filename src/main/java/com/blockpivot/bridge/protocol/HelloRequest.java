package com.blockpivot.bridge.protocol;

import java.util.Set;
import java.util.UUID;

/** Loader-neutral bridge registration proposal. Authentication credentials travel separately via TLS. */
public record HelloRequest(String schema,UUID pluginInstanceId,LoaderKind loader,String minecraftVersion,String bridgeVersion,Set<String> capabilities,int protocolMajor){
    public HelloRequest{
        if(!BridgeSchemas.HELLO.equals(schema)||pluginInstanceId==null||loader==null)throw new IllegalArgumentException("Invalid hello identity");
        if(minecraftVersion==null||!minecraftVersion.matches("[0-9A-Za-z._+-]{1,32}")||bridgeVersion==null||!bridgeVersion.matches("[0-9A-Za-z._+-]{1,32}"))throw new IllegalArgumentException("Invalid version");
        if(protocolMajor!=BridgeSchemas.PROTOCOL_MAJOR)throw new IllegalArgumentException("Unsupported bridge protocol major");
        if(capabilities==null||capabilities.size()>32||capabilities.stream().anyMatch(c->c==null||!BridgeCapabilities.allowed(c)))throw new IllegalArgumentException("Unsupported bridge capability");capabilities=Set.copyOf(capabilities);
    }
}
