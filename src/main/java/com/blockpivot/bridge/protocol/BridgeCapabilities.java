package com.blockpivot.bridge.protocol;

import java.util.Set;

/** Protocol capability identifiers; granted privileges require separate daemon policy intersection. */
public final class BridgeCapabilities {
    public static final String PLAYER_INVENTORY_READ="player.inventory.read";
    public static final String OFFLINE_PLAYERDATA_READ="offline.playerdata.read";
    public static final String SKILL_REGISTER="skill.register";
    public static final String SKILL_INVOKE="skill.invoke";
    private static final Set<String> ALLOWED=Set.of(PLAYER_INVENTORY_READ,OFFLINE_PLAYERDATA_READ,SKILL_REGISTER,SKILL_INVOKE);
    private BridgeCapabilities(){}
    /**
     * Null-tolerant membership test. {@code Set.of(...).contains(null)} throws
     * {@link NullPointerException}, so an unvalidated caller passing null would crash instead of
     * being denied; capability checks must always fail closed.
     */
    public static boolean allowed(String value){return value!=null&&ALLOWED.contains(value);}
    public static Set<String> allowedValues(){return ALLOWED;}
}
