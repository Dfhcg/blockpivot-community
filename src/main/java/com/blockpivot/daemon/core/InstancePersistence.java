package com.blockpivot.daemon.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Append-only, bounded registry of instance metadata for daemon restart continuity. The file
 * stores only id, name, working directory and command; runtime state (process, console, state)
 * is never persisted. Every record is a single line of tab-separated, percent-escaped UTF-8.
 * Load is fail-closed: malformed lines, paths outside the root, duplicate ids or overly long
 * values cause an empty snapshot plus an error flag rather than partial trust.
 */
public final class InstancePersistence {
    public record Entry(UUID id,String name,Path workingDirectory,List<String> command) {
        public Entry {
            Objects.requireNonNull(id);Objects.requireNonNull(name);Objects.requireNonNull(workingDirectory);command=List.copyOf(Objects.requireNonNull(command));
        }
    }
    public record Snapshot(List<Entry> entries,boolean intact,String error) { }
    private static final int MAX_LINE=8*1024,MAX_LINES=4096;
    private final Path file;
    private final Path root;
    public InstancePersistence(Path root,Path file){this.root=canonicalRoot(root);this.file=Objects.requireNonNull(file).toAbsolutePath().normalize();}
    private static Path canonicalRoot(Path root){
        try{return Objects.requireNonNull(root).toAbsolutePath().normalize().toRealPath();}
        catch(IOException failure){return Objects.requireNonNull(root).toAbsolutePath().normalize();}
    }
    /** Normalizes a caller-supplied path to the canonical root's coordinate space (resolves Windows 8.3). */
    private Path normalizeWithinRoot(Path path){
        Path absolute=path.toAbsolutePath().normalize();
        try{return absolute.toRealPath();}
        catch(IOException failure){return absolute;}
    }
    /** Writes the snapshot atomically; records stay bounded by MAX_LINES. */
    public void save(List<Entry> entries) throws IOException {
        Objects.requireNonNull(entries);
        if(entries.size()>MAX_LINES)throw new IllegalArgumentException("Too many instance records");
        StringBuilder out=new StringBuilder();
        for(Entry entry:entries){
            String name=encode(entry.name());if(name.length()>200)throw new IllegalArgumentException("Instance name too long");
            Path cwd=normalizeWithinRoot(entry.workingDirectory());
            if(!cwd.startsWith(root))throw new IllegalArgumentException("Instance path outside root");
            if(entry.command().isEmpty()||entry.command().size()>32)throw new IllegalArgumentException("Invalid command");
            StringBuilder commands=new StringBuilder();
            for(int i=0;i<entry.command().size();i++){if(i>0)commands.append(',');commands.append(encode(entry.command().get(i)));}
            String line=entry.id()+"\t"+name+"\t"+encode(cwd.toString())+"\t"+commands+"\n";
            if(line.length()>MAX_LINE)throw new IllegalArgumentException("Instance record too long");
            out.append(line);
        }
        Path parent=file.getParent();if(parent!=null)Files.createDirectories(parent);
        Path temp=file.resolveSibling(file.getFileName().toString()+"."+UUID.randomUUID()+".tmp");
        try{
            try(FileChannel channel=FileChannel.open(temp,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE))){
                channel.write(ByteBuffer.wrap(out.toString().getBytes(StandardCharsets.UTF_8)));channel.force(true);
            }
            try{Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException e){throw new IOException("Atomic move required for instance persistence",e);}
        }finally{try{Files.deleteIfExists(temp);}catch(IOException ignored){/* best effort */}}
    }
    /** Deletes the metadata snapshot file; missing file is a no-op. */
    public void delete() throws IOException { Files.deleteIfExists(file); }
    /** Loads the snapshot; any corruption yields an empty list with intact=false. */
    public Snapshot load(){
        if(!Files.exists(file))return new Snapshot(List.of(),true,null);
        try{
            if(!Files.isRegularFile(file))return new Snapshot(List.of(),false,"not_regular");
            long size=Files.size(file);
            if(size>MAX_LINES*(long)MAX_LINE)return new Snapshot(List.of(),false,"too_large");
            List<String> lines=Files.readAllLines(file,StandardCharsets.UTF_8);
            if(lines.size()>MAX_LINES)return new Snapshot(List.of(),false,"too_many_lines");
            List<Entry> entries=new ArrayList<>();Set<UUID> seen=new java.util.HashSet<>();
            for(String line:lines){
                if(line.isEmpty())continue;
                if(line.length()>MAX_LINE)return new Snapshot(List.of(),false,"line_too_long");
                String[] parts=line.split("\t",-1);
                if(parts.length!=4)return new Snapshot(List.of(),false,"bad_columns");
                UUID id;
                try{id=UUID.fromString(parts[0]);}catch(IllegalArgumentException badId){return new Snapshot(List.of(),false,"bad_id");}
                if(!seen.add(id))return new Snapshot(List.of(),false,"duplicate_id");
                String name,cwdText;
                List<String> command=new ArrayList<>();
                try{
                    name=decode(parts[1]);
                    cwdText=decode(parts[2]);
                    if(!parts[3].isEmpty())for(String item:parts[3].split(",",-1))command.add(decode(item));
                }catch(IllegalArgumentException badField){return new Snapshot(List.of(),false,"bad_escape");}
                Path cwd;
                try{cwd=normalizeWithinRoot(Path.of(cwdText));}
                catch(RuntimeException badPath){return new Snapshot(List.of(),false,"bad_path");}
                if(!cwd.startsWith(root))return new Snapshot(List.of(),false,"path_outside_root");
                if(command.isEmpty()||command.size()>32)return new Snapshot(List.of(),false,"bad_command");
                entries.add(new Entry(id,name,cwd,command));
            }
            return new Snapshot(List.copyOf(entries),true,null);
        }catch(RuntimeException|IOException failure){return new Snapshot(List.of(),false,failure.getClass().getSimpleName());}
    }
    private static String encode(String value){
        if(value==null)throw new IllegalArgumentException("Invalid value");
        StringBuilder out=new StringBuilder();
        for(byte b:value.getBytes(StandardCharsets.UTF_8)){
            int c=b&0xff;
            if((c>='a'&&c<='z')||(c>='A'&&c<='Z')||(c>='0'&&c<='9')||c=='.'||c=='-'||c=='_'||c=='/'||c==':'||c=='\\')out.append((char)c);
            else out.append('%').append(Character.toUpperCase(Character.forDigit(c>>>4,16))).append(Character.toUpperCase(Character.forDigit(c&0xf,16)));
        }
        return out.toString();
    }
    private static String decode(String value){
        if(value==null)throw new IllegalArgumentException("Invalid value");
        byte[] bytes=new byte[value.length()];
        int length=0;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(c=='%'){
                if(i+2>=value.length())throw new IllegalArgumentException("Bad escape");
                int hi=Character.digit(value.charAt(i+1),16),lo=Character.digit(value.charAt(i+2),16);
                if(hi<0||lo<0)throw new IllegalArgumentException("Bad escape");
                bytes[length++]=(byte)((hi<<4)|lo);i+=2;
            }else if(c>0x7F){
                // encode() never emits raw bytes above 0x7F, so this file was hand-edited or
                // corrupted. Narrowing a UTF-16 char to a single byte used to turn "名字" into
                // CR + 'W' — fabricating control characters while still reporting intact=true.
                throw new IllegalArgumentException("Unescaped non-ASCII byte");
            }else bytes[length++]=(byte)c;
        }
        return new String(bytes,0,length,StandardCharsets.UTF_8);
    }
}
