package com.blockpivot.bridge.protocol;

/** Protocol identifiers shared by loader adapters; no loader APIs belong here. */
public final class BridgeSchemas {
    public static final int PROTOCOL_MAJOR = 1;
    public static final String HELLO = "bp.bridge.hello/1";
    public static final String HEARTBEAT = "bp.bridge.heartbeat/1";
    public static final String INVENTORY_QUERY = "bp.bridge.inventory-query/1";
    public static final String INVENTORY_RESULT = "bp.bridge.inventory-result/1";
    public static final String OFFLINE_PLAYERDATA_QUERY = "bp.bridge.offline-playerdata-query/1";
    public static final String OFFLINE_PLAYERDATA_RESULT = "bp.bridge.offline-playerdata-result/1";
    public static final String SKILL_INVOKE = "bp.bridge.skill-invoke/1";
    public static final String SKILL_REGISTER = "bp.bridge.skill-register/1";
    public static final String SKILL_RESULT = "bp.bridge.skill-result/1";
    /*
     * Deliberately no card/redemption schema here. Card issuance, redemption and voiding are
     * platform authority and the bridge never carries them; a "bp.bridge.card-check/1" constant
     * used to sit here unused, inviting exactly the boundary violation the design forbids.
     */
    private BridgeSchemas() { }
}
