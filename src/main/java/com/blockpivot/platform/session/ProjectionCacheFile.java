package com.blockpivot.platform.session;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Atomic encrypted projection cache file per phase 1 section 6. Format:
 * magic "BPC1" | metadata length | metadata text | nonce+ciphertext+tag. Metadata is
 * authenticated via the GCM AAD. Writes go to a temporary sibling, are fsync'd, then atomically
 * renamed; failed verification or version rollback never replaces the existing file. POSIX
 * permissions are restricted to owner read/write where supported (0o600).
 */
public final class ProjectionCacheFile {
    private static final byte[] MAGIC={'B','P','C','1'};
    private static final int MAX_METADATA=512,MAX_FILE=128*1024,NONCE=12,TAG=16;
    private static final SecureRandom RNG=new SecureRandom();
    private final Path path;
    public ProjectionCacheFile(Path path){this.path=Objects.requireNonNull(path);}
    /** Atomically replaces the cache. Refuses (returns false) when incoming metadata would roll back. */
    public boolean store(byte[] key,ProjectionCache.Metadata metadata,byte[] plaintext)throws Exception {
        Objects.requireNonNull(key);Objects.requireNonNull(metadata);Objects.requireNonNull(plaintext);
        if(isRollback(metadata,key))return false;
        byte[] blob=ProjectionCache.seal(key,metadata,plaintext);
        ByteBuffer head=encodeMetadata(metadata);
        byte[] metadataBytes=new byte[head.remaining()];head.get(metadataBytes);
        Path parent=path.toAbsolutePath().getParent();
        if(parent!=null)Files.createDirectories(parent);
        Path temp=parent==null?Path.of(path.getFileName().toString()+".tmp"):parent.resolve(path.getFileName().toString()+"."+Long.toHexString(RNG.nextLong())+".tmp");
        try{
            try(FileChannel channel=FileChannel.open(temp,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE))){
                channel.write(ByteBuffer.wrap(MAGIC));
                channel.write(ByteBuffer.wrap(new byte[]{(byte)(metadataBytes.length>>>8),(byte)metadataBytes.length}));
                channel.write(ByteBuffer.wrap(metadataBytes));
                channel.write(ByteBuffer.wrap(blob));
                channel.force(true);
            }
            restrict(temp);
            try{Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException unsupported){throw new IOException("Atomic move required for projection cache",unsupported);}
            return true;
        }finally{
            try{Files.deleteIfExists(temp);}catch(IOException ignored){/* cleanup best effort */}
        }
    }
    /** Reads and authenticates the cache; returns null on any corruption, tamper, or rollback. */
    public ProjectionCache.Opened load(byte[] key)throws Exception {
        Objects.requireNonNull(key);
        if(!Files.isRegularFile(path))return null;
        byte[] all=Files.readAllBytes(path);
        if(all.length < 6 + NONCE + TAG + 12 || all.length > MAX_FILE) return null;
        for(int i=0;i<MAGIC.length;i++)if(all[i]!=MAGIC[i])return null;
        int metadataLength=((all[4]&0xff)<<8)|(all[5]&0xff);
        if(metadataLength<=0||metadataLength>MAX_METADATA||all.length<=6+metadataLength+NONCE+TAG)return null;
        byte[] metadataBytes=Arrays.copyOfRange(all,6,6+metadataLength);
        ProjectionCache.Metadata metadata=decodeMetadata(metadataBytes);
        if(metadata==null)return null;
        byte[] blob=Arrays.copyOfRange(all,6+metadataLength,all.length);
        return ProjectionCache.unseal(key,blob,metadata);
    }
    /** True when the existing record cannot be authenticated or would be rolled back by incoming. */
    public boolean isRollback(ProjectionCache.Metadata incoming,byte[] key){
        if(incoming==null||key==null)return true;
        try{
            if(!Files.exists(path))return false;
            ProjectionCache.Opened current=load(key);
            if(current==null)return true;
            return ProjectionCache.isRollback(current.metadata(),incoming);
        }catch(Exception failure){return true;}
    }
    public boolean delete(){try{return Files.deleteIfExists(path);}catch(IOException failure){return false;}}
    private static void restrict(Path file){
        try{Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));}
        catch(Exception unsupported){/* non-POSIX filesystem; Windows ACL policy is phase 8 */}
    }
    private static ByteBuffer encodeMetadata(ProjectionCache.Metadata m){
        StringBuilder out=new StringBuilder();
        out.append("V1\n").append(m.siteId()).append('\n').append(m.bindingVersion()).append('\n').append(m.subscriptionVersion()).append('\n').append(m.tierRevision()).append('\n')
            .append(m.fetchedAt().toEpochMilli()).append('\n').append(m.validUntil().toEpochMilli()).append('\n').append(m.serverTime().toEpochMilli()).append('\n')
            .append(java.util.HexFormat.of().formatHex(m.sourceSignature()));
        return ByteBuffer.wrap(out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static ProjectionCache.Metadata decodeMetadata(byte[] bytes){
        try{
            String text=new String(bytes,java.nio.charset.StandardCharsets.UTF_8);
            String[] parts=text.split("\n",-1);
            if(parts.length!=9||!"V1".equals(parts[0]))return null;
            UUID site=UUID.fromString(parts[1]);
            long binding=Long.parseLong(parts[2]),subscription=Long.parseLong(parts[3]),tier=Long.parseLong(parts[4]);
            Instant fetched=Instant.ofEpochMilli(Long.parseLong(parts[5])),valid=Instant.ofEpochMilli(Long.parseLong(parts[6])),server=Instant.ofEpochMilli(Long.parseLong(parts[7]));
            byte[] signature=java.util.HexFormat.of().parseHex(parts[8]);
            return new ProjectionCache.Metadata(site,binding,subscription,tier,fetched,valid,server,signature);
        }catch(RuntimeException failure){return null;}
    }
}
