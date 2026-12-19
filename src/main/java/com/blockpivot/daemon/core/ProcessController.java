package com.blockpivot.daemon.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Explicit-argv process adapter; no shell expansion is performed. */
public final class ProcessController implements AutoCloseable {
    private static final int MAX_LINE_CHARS=16*1024;
    private final Path allowedRoot;
    private final List<String> command;
    private final ConsoleRingBuffer console;
    private final ExecutorService ioExecutor=newVirtualThreadExecutor();
    /** Java 21 uses virtual threads; on Java 17 fall back to daemon thread pool so the prototype stays usable. */
    private static ExecutorService newVirtualThreadExecutor(){
        try{return (ExecutorService)Executors.class.getMethod("newVirtualThreadPerTaskExecutor").invoke(null);}
        catch(ReflectiveOperationException|RuntimeException unavailable){
            return Executors.newCachedThreadPool(runnable->{Thread thread=new Thread(runnable,"bp-process-io");thread.setDaemon(true);return thread;});
        }
    }
    private final AtomicReference<Process> process=new AtomicReference<>();
    private boolean containsSymlink(Path candidate){Path absolute=candidate.toAbsolutePath().normalize();if(!absolute.startsWith(allowedRoot))return true;Path current=allowedRoot;for(Path part:allowedRoot.relativize(absolute)){current=current.resolve(part);if(Files.isSymbolicLink(current))return true;}return false;}
    public ProcessController(Path allowedRoot,List<String> command,ConsoleRingBuffer console){
        Objects.requireNonNull(allowedRoot);
        Path normalized=allowedRoot.toAbsolutePath().normalize();
        try{normalized=normalized.toRealPath();}catch(IOException missing){/* keep normalized; start() re-validates availability */}
        this.allowedRoot=normalized;
        Objects.requireNonNull(command);this.console=Objects.requireNonNull(console);
        if(command.isEmpty()||command.size()>32||command.stream().anyMatch(s->s==null||s.isEmpty()||s.length()>4096||s.indexOf('\0')>=0))throw new IllegalArgumentException("Invalid process command");
        this.command=List.copyOf(command);
    }
    /** Returns the explicit argv used for this instance (metadata listing only). */
    public List<String> command(){return command;}
    public synchronized void start(Path workingDirectory)throws IOException{
        Path root,cwd;try{root=allowedRoot.toRealPath();cwd=workingDirectory.toAbsolutePath().normalize().toRealPath();}catch(IOException e){throw new IllegalArgumentException("Working directory unavailable",e);}
        if(!cwd.startsWith(root)||!Files.isDirectory(cwd)||containsSymlink(cwd))throw new IllegalArgumentException("Working directory outside allowed root or uses symbolic link");
        Process previous=process.get();if(previous!=null&&previous.isAlive())throw new IllegalStateException("Process already running");
        // The pumps must be committed to the executor before the child exists. If the executor is
        // already shut down (closed controller), submitting after start() left a live child with no
        // reader on its stdout/stderr: its pipes fill, the child wedges forever, and nothing owns it.
        if(ioExecutor.isShutdown())throw new IllegalStateException("Process controller is closed");
        Process p=new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(false).start();
        process.set(p);
        try{
            ioExecutor.submit(()->pump(p.getInputStream(),"stdout"));ioExecutor.submit(()->pump(p.getErrorStream(),"stderr"));
            ioExecutor.submit(()->{try{int exit=p.waitFor();console.append("stdout","[process exited code="+exit+"]");}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{process.compareAndSet(p,null);}});
        }catch(RuntimeException rejected){
            // Never leave a child behind when its I/O handlers could not be scheduled.
            process.compareAndSet(p,null);
            p.destroyForcibly();
            try{p.waitFor(2,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            throw rejected;
        }
    }
    private void pump(java.io.InputStream stream,String name){
        try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(stream,StandardCharsets.UTF_8))){
            StringBuilder line=new StringBuilder();char[] chunk=new char[2048];boolean truncated=false;int count;
            while((count=reader.read(chunk))>=0){for(int i=0;i<count;i++){char c=chunk[i];if(c=='\n'){appendLine(name,line,truncated);line.setLength(0);truncated=false;}else if(c!='\r'){if(line.length()<MAX_LINE_CHARS)line.append(c);else{appendLine(name,line,true);line.setLength(0);truncated=false;}}}}
            if(!line.isEmpty()||truncated)appendLine(name,line,truncated);
        }catch(IOException e){console.append("stderr","[process output stream closed]");}
    }
    private void appendLine(String stream,StringBuilder line,boolean truncated){console.append(stream,truncated?line+" [line truncated]":line.toString());}
    public boolean writeConsole(String line)throws IOException{
        if(line==null||line.length()>4096||line.indexOf('\n')>=0||line.indexOf('\r')>=0||line.indexOf('\0')>=0)throw new IllegalArgumentException("Invalid console line");
        Process p=process.get();if(p==null||!p.isAlive())return false;synchronized(p){p.getOutputStream().write((line+"\n").getBytes(StandardCharsets.UTF_8));p.getOutputStream().flush();}return true;
    }
    public boolean isRunning(){Process p=process.get();return p!=null&&p.isAlive();}
    public synchronized boolean stopGracefully(long timeout,TimeUnit unit)throws InterruptedException{
        if(timeout<1||unit==null)throw new IllegalArgumentException("Invalid stop timeout");
        Process p=process.get();if(p==null)return true;
        if(p.isAlive())p.destroy();
        if(!p.waitFor(timeout,unit)){
            // Escalate once to a forced termination so a wedged child cannot outlive the daemon request.
            if(p.isAlive())p.destroyForcibly();
            if(!p.waitFor(Math.min(unit.toSeconds(timeout),5)+1,TimeUnit.SECONDS))return false;
        }
        process.compareAndSet(p,null);return true;
    }
    @Override public void close(){Process p=process.get();if(p!=null&&p.isAlive())p.destroy();ioExecutor.shutdown();}
}
