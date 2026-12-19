package com.blockpivot.bridge.protocol;

import java.util.List;
import java.util.Map;

/** Loader-neutral, bounded item snapshot; component values are sanitized summaries, never raw NBT. */
public record PlayerItem(String namespace,String itemId,int count,String displayName,List<String> lore,List<Enchantment> enchantments,Map<String,String> components){
    public record Enchantment(String id,int level){public Enchantment{if(id==null||!id.matches("[a-z0-9_.-]{1,96}:[a-z0-9_./-]{1,128}")||level<0||level>255)throw new IllegalArgumentException("Invalid enchantment");}}
    public PlayerItem{
        if(namespace==null||!namespace.matches("[a-z0-9_.-]{1,96}")||itemId==null||!itemId.matches("[a-z0-9_./-]{1,128}"))throw new IllegalArgumentException("Invalid item identifier");
        if(count<0||count>999||displayName==null||displayName.length()>256||containsUnsafeControl(displayName))throw new IllegalArgumentException("Invalid item fields");
        if(lore==null||lore.size()>128||lore.stream().anyMatch(x->x==null||x.length()>512||containsUnsafeControl(x)))throw new IllegalArgumentException("Invalid lore");
        if(enchantments==null||enchantments.size()>64||components==null||components.size()>128)throw new IllegalArgumentException("Invalid item metadata");
        if(components.entrySet().stream().anyMatch(e->e.getKey()==null||!e.getKey().matches("[a-z0-9_.-]{1,96}:[a-z0-9_./-]{1,128}")||e.getValue()==null||e.getValue().length()>2048||containsUnsafeControl(e.getValue())))throw new IllegalArgumentException("Invalid component summary");
        lore=List.copyOf(lore);enchantments=List.copyOf(enchantments);components=Map.copyOf(components);
    }
    private static boolean containsUnsafeControl(String s){return s.codePoints().anyMatch(c->Character.isISOControl(c)&&c!='\t');}
}
