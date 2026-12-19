package com.blockpivot.daemon.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Runtime registry; optionally persists instance metadata across restarts via {@link InstancePersistence}. */
public final class InstanceRegistry implements AutoCloseable {
    public record Instance(UUID id,String name,Path workingDirectory,InstanceStateMachine lifecycle,ConsoleRingBuffer console,ProcessController process) { }
    private final Path root;private final Map<UUID,Instance> instances=new ConcurrentHashMap<>();private final InstancePersistence persistence;private final RuntimeEvents events;private volatile boolean closed;
    private volatile boolean restoreIntact=true;
    public InstanceRegistry(Path root){this(root,null,null);}
    /** @param persistence optional metadata snapshot; when provided, existing records are restored as STOPPED and every change is saved. */
    public InstanceRegistry(Path root,InstancePersistence persistence){this(root,persistence,null);}
    /** @param events optional bounded runtime event stream; instance create/restore events are published here. */
    public InstanceRegistry(Path root,InstancePersistence persistence,RuntimeEvents events){
        try{this.root=root.toAbsolutePath().normalize().toRealPath();}catch(java.io.IOException e){throw new IllegalArgumentException("Configured instance root must exist",e);}
        if(!Files.isDirectory(this.root)||Files.isSymbolicLink(root))throw new IllegalArgumentException("Configured instance root must be a real directory");
        this.persistence=persistence;this.events=events;
        if(persistence!=null)restore(persistence.load());
    }
    private void restore(InstancePersistence.Snapshot snapshot){
        restoreIntact=snapshot.intact();
        if(!snapshot.intact())return;
        for(InstancePersistence.Entry entry:snapshot.entries()){
            Path cwd=entry.workingDirectory();
            if(!cwd.startsWith(root)||!Files.isDirectory(cwd)||containsSymlink(cwd)){restoreIntact=false;instances.clear();return;}
            if(entry.name()==null||entry.name().isBlank()||entry.name().length()>80||entry.name().chars().anyMatch(Character::isISOControl)){restoreIntact=false;instances.clear();return;}
            try{add(entry.id(),entry.name(),cwd,entry.command());publish(RuntimeEvents.Kind.INSTANCE_RESTORED,entry.id(),entry.name());}
            catch(RuntimeException failure){restoreIntact=false;instances.clear();return;}
        }
    }
    private Instance add(UUID id,String name,Path cwd,List<String> command){
        var console=new ConsoleRingBuffer(2_000,16*1024);ProcessController process;
        try{process=new ProcessController(root,command,console);}
        catch(RuntimeException invalid){throw new IllegalStateException("Stored instance command is invalid",invalid);}
        Instance instance=new Instance(id,name,cwd,new InstanceStateMachine(),console,process);
        synchronized(this){if(closed){process.close();throw new IllegalStateException("Registry is closed");}instances.put(id,instance);}return instance;
    }
    public Instance create(String name,Path workingDirectory,List<String> command){
        if(closed)throw new IllegalStateException("Registry is closed");if(workingDirectory==null)throw new IllegalArgumentException("Working directory is required");
        if(name==null||name.isBlank()||name.length()>80||name.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid instance name");if(command==null||command.isEmpty()||command.size()>32)throw new IllegalArgumentException("Invalid process command");
        Path cwd=workingDirectory.isAbsolute()?workingDirectory.normalize():root.resolve(workingDirectory).normalize();
        try{Path realCwd=cwd.toRealPath();if(!realCwd.startsWith(root)||!Files.isDirectory(realCwd)||containsSymlink(realCwd))throw new IllegalArgumentException("Instance path resolves outside configured root or uses a symbolic link");cwd=realCwd;}catch(java.io.IOException e){throw new IllegalArgumentException("Instance path unavailable",e);}
        Instance instance=add(UUID.randomUUID(),name,cwd,command);
        try{persist();}
        catch(RuntimeException failure){synchronized(this){instances.remove(instance.id());}instance.process().close();throw failure;}
        publish(RuntimeEvents.Kind.INSTANCE_CREATED,instance.id(),name);
        return instance;
    }
    private void publish(RuntimeEvents.Kind kind,UUID instanceId,String detail){if(events!=null)events.publish(kind,instanceId,detail);}
    /** Publishes a lifecycle event if an event stream was provided. */
    public void record(RuntimeEvents.Kind kind,UUID instanceId,String detail){publish(kind,instanceId,detail);}
    /** Returns the bounded runtime event stream when configured, otherwise null. */
    public RuntimeEvents events(){return events;}
    private void persist(){if(persistence==null)return;try{synchronized(this){List<InstancePersistence.Entry> entries=instances.values().stream().map(i->new InstancePersistence.Entry(i.id(),i.name(),i.workingDirectory(),i.process().command())).toList();persistence.save(entries);}}catch(java.io.IOException|RuntimeException failure){throw new IllegalStateException("Instance metadata persistence failed",failure);}}
    /** Deletes the metadata file for the registry's persistence (if any); no-op without persistence. */
    public void clearPersistence(){if(persistence==null)return;try{persistence.delete();}catch(java.io.IOException failure){throw new IllegalStateException("Instance metadata delete failed",failure);}}
    /** True when the last restored snapshot (if any) was intact. */
    public boolean restoreIntact(){return restoreIntact;}
    private boolean containsSymlink(Path candidate){Path absolute=candidate.toAbsolutePath().normalize();if(!absolute.startsWith(root))return true;Path current=root;for(Path part:root.relativize(absolute)){current=current.resolve(part);if(Files.isSymbolicLink(current))return true;}return false;}
    public Instance get(UUID id){return instances.get(id);}public Map<UUID,Instance> snapshot(){return Map.copyOf(instances);}public Path root(){return root;}
    @Override public void close(){synchronized(this){if(closed)return;closed=true;}instances.values().forEach(i->i.process().close());}
}
