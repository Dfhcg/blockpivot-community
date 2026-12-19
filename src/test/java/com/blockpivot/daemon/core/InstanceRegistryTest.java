package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class InstanceRegistryTest {
    @TempDir Path root;
    @Test void rejectsPathsOutsideRootAndAllowsChildDirectory() throws Exception {
        Path child=Files.createDirectory(root.resolve("child"));
        try(var registry=new InstanceRegistry(root)) {
            assertThrows(IllegalArgumentException.class,()->registry.create("escape",root.getParent(),List.of("java","-version")));
            var accepted=registry.create("local",child,List.of("java","-version"));
            assertEquals(child.toRealPath(),accepted.workingDirectory().toRealPath());
            assertThrows(IllegalArgumentException.class,()->registry.create("relative-escape",Path.of(".."),List.of("java","-version")));
            assertSame(accepted,registry.get(accepted.id()));
        }
    }
    @Test void rejectsSymbolicLinkEscapingRootWhenSupported() throws Exception {
        Path outside=Files.createTempDirectory("bp-outside-");Path link=root.resolve("link");
        try { Files.createSymbolicLink(link,outside); }
        catch(UnsupportedOperationException|SecurityException|java.io.IOException e){return;}
        try(var registry=new InstanceRegistry(root)){assertThrows(IllegalArgumentException.class,()->registry.create("escape",link,List.of("java","-version")));}
    }
}
