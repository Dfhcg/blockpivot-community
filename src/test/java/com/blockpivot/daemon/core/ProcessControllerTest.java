package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProcessControllerTest {
    @TempDir Path root;
    // python/python3 is not guaranteed to exist. On this host `python` resolves to a Microsoft
    // Store placeholder that prints an install notice and exits, so the test observed no output and
    // failed for a reason unrelated to the property under test. Use the running JDK instead: it is
    // always present and can emit an arbitrarily long line without a newline.
    private static String python(){return java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString();}
    @Test void outputLinesAreBoundedEvenWithoutNewlines()throws Exception{
        var console=new ConsoleRingBuffer(10,1000);var controller=new ProcessController(root,List.of(python(),"-Xshare:auto","-XX:TieredStopAtLevel=1","-cp",System.getProperty("bp.testgen",""),"EmitNoNewline"),console);
        try{controller.start(root);long until=System.nanoTime()+java.time.Duration.ofSeconds(5).toNanos();while(console.after(0,10).isEmpty()&&System.nanoTime()<until)Thread.sleep(25);var lines=console.after(0,10);assertFalse(lines.isEmpty(),"console lines: "+lines);assertTrue(lines.stream().allMatch(l->l.text().length()<=16*1024+32));}finally{controller.stopGracefully(2,java.util.concurrent.TimeUnit.SECONDS);controller.close();}
    }
    @Test void consoleRejectsLineBreaksAndNul()throws Exception{
        var controller=new ProcessController(root,List.of(python(),"-XX:TieredStopAtLevel=1","-cp",System.getProperty("bp.testgen",""),"Sleep30"),new ConsoleRingBuffer(10,1000));
        try{assertThrows(IllegalArgumentException.class,()->controller.writeConsole("stop\nexit"));assertThrows(IllegalArgumentException.class,()->controller.writeConsole("x\0y"));}finally{controller.close();}
    }
}
