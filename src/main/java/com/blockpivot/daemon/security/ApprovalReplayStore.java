package com.blockpivot.daemon.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable replay registry for approval ids across daemon restarts. Stores id and expiry epoch
 * seconds, one per line. Load is fail-closed per record: malformed lines are skipped while
 * marking the snapshot not clean, so callers can refuse to trust a suspicious file. The file is
 * bounded in size and pruned of expired entries on save.
 */
public final class ApprovalReplayStore {
    public record Loaded(List<Entry> entries,boolean clean) { }
    public record Entry(UUID id,long expiryEpochSeconds) { }
    private static final int MAX_LINES=50_000;
    /** Line count that triggers a compacting rewrite instead of an append. */
    private static final int COMPACT_LINES=5_000;
    private final Path file;
    /** Cached line count for append budgeting; -1 means "not measured yet". */
    private long knownLines=-1;
    /** Parent directory is created once instead of on every append. */
    private boolean directoryReady;
    public ApprovalReplayStore(Path file){this.file=Objects.requireNonNull(file).toAbsolutePath().normalize();}
    /**
     * Appends a single consumed id. Rewriting the whole file per approval made total write volume
     * grow with the square of the entry count; appending keeps each approval O(1). A full rewrite
     * happens only when the file has grown past {@link #COMPACT_LINES}, which also prunes expired ids.
     */
    public void append(Entry entry,long nowEpochSeconds) throws IOException {
        Objects.requireNonNull(entry);
        if(entry.id()==null||entry.expiryEpochSeconds()<=nowEpochSeconds)return;
        if(!directoryReady){Path parent=file.getParent();if(parent!=null)Files.createDirectories(parent);directoryReady=true;}
        if(knownLines<0)knownLines=countLines();
        if(knownLines>=COMPACT_LINES){compact(entry,nowEpochSeconds);return;}
        String line=entry.id()+"\t"+entry.expiryEpochSeconds()+"\n";
        Files.writeString(file,line,java.nio.charset.StandardCharsets.UTF_8,
            java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND,java.nio.file.StandardOpenOption.WRITE);
        knownLines++;
    }
    private long countLines() throws IOException {
        if(!Files.isRegularFile(file))return 0;
        try(var lines=Files.lines(file,java.nio.charset.StandardCharsets.UTF_8)){return lines.count();}
    }
    /** Rewrites the file from live entries plus one new entry, dropping expired and duplicate ids. */
    private void compact(Entry extra,long nowEpochSeconds) throws IOException {
        Loaded loaded=load();
        java.util.LinkedHashMap<UUID,Long> live=new java.util.LinkedHashMap<>();
        if(loaded.clean())for(Entry entry:loaded.entries())if(entry.expiryEpochSeconds()>nowEpochSeconds)live.put(entry.id(),entry.expiryEpochSeconds());
        live.put(extra.id(),extra.expiryEpochSeconds());
        save(live.entrySet().stream().map(e->new Entry(e.getKey(),e.getValue())).toList(),nowEpochSeconds);
        knownLines=live.size();
    }
    /** Saves only entries expiring after now. */
    public void save(List<Entry> entries,long nowEpochSeconds) throws IOException {
        Objects.requireNonNull(entries);
        StringBuilder out=new StringBuilder();
        int count=0;
        for(Entry entry:entries){
            if(entry==null||entry.id()==null||entry.expiryEpochSeconds()<=nowEpochSeconds)continue;
            if(++count>MAX_LINES)throw new IllegalArgumentException("Too many replay entries");
            out.append(entry.id()).append('\t').append(entry.expiryEpochSeconds()).append('\n');
        }
        Path parent=file.getParent();if(parent!=null)Files.createDirectories(parent);
        Files.writeString(file,out.toString(),java.nio.charset.StandardCharsets.UTF_8,
            java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,java.nio.file.StandardOpenOption.WRITE);
    }
    /** Loads entries. Missing file yields an empty clean snapshot; malformed lines set clean=false. */
    public Loaded load(){
        if(!Files.exists(file))return new Loaded(List.of(),true);
        try{
            if(!Files.isRegularFile(file))return new Loaded(List.of(),false);
            List<String> lines=Files.readAllLines(file,java.nio.charset.StandardCharsets.UTF_8);
            if(lines.size()>MAX_LINES)return new Loaded(List.of(),false);
            java.util.ArrayList<Entry> entries=new java.util.ArrayList<>();
            boolean clean=true;java.util.HashSet<UUID> seen=new java.util.HashSet<>();
            for(String line:lines){
                if(line.isEmpty())continue;
                String[] parts=line.split("\t",-1);
                if(parts.length!=2){clean=false;continue;}
                try{
                    UUID id=UUID.fromString(parts[0]);long expiry=Long.parseLong(parts[1]);
                    if(expiry<=0||!seen.add(id)){clean=false;continue;}
                    entries.add(new Entry(id,expiry));
                }catch(RuntimeException malformed){clean=false;}
            }
            return new Loaded(List.copyOf(entries),clean);
        }catch(IOException|RuntimeException failure){return new Loaded(List.of(),false);}
    }
    /** True when the id is recorded as consumed with an expiry still in the future. */
    public boolean isConsumed(UUID id,long nowEpochSeconds){
        if(id==null)return false;
        for(Entry entry:load().entries())if(entry.id().equals(id)&&entry.expiryEpochSeconds()>nowEpochSeconds)return true;
        return false;
    }
    public boolean delete(){try{return Files.deleteIfExists(file);}catch(IOException failure){return false;}}
}
