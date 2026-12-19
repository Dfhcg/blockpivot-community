package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class BridgeDtoTest {
    @Test void validatesBoundedItemAndInventoryDtos(){
        var item=new PlayerItem("minecraft","stone",64,"Stone",List.of(),List.of(),Map.of("minecraft:custom_model_data","1"));
        var result=new InventoryResult(BridgeSchemas.INVENTORY_RESULT,UUID.randomUUID(),UUID.randomUUID(),true,Instant.now(),List.of(new InventoryResult.Slot(0,item)));
        assertEquals(1,result.items().size());
        assertThrows(IllegalArgumentException.class,()->new PlayerItem("minecraft","stone",1000,"Stone",List.of(),List.of(),Map.of()));
        assertThrows(IllegalArgumentException.class,()->new InventoryResult(BridgeSchemas.INVENTORY_RESULT,UUID.randomUUID(),UUID.randomUUID(),false,Instant.now(),java.util.Collections.nCopies(257,new InventoryResult.Slot(0,item))));
    }
    @Test void parsesOnlyKnownLoaders(){assertEquals(LoaderKind.NEOFORGE,LoaderKind.parse("neoforge"));assertThrows(IllegalArgumentException.class,()->LoaderKind.parse("custom-loader"));}
}
