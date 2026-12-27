package com.blockpivot.daemon.http;

import com.blockpivot.daemon.core.InstanceOperations;
import com.blockpivot.daemon.core.InstanceRegistry;
import com.blockpivot.daemon.core.ResourceSampler;
import com.blockpivot.daemon.security.AdminApprovalVerifier;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Package-private route dispatcher for the local daemon prototype. */
final class Router {
    private static final String INSTANCE_ID="[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-5][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}";
    private static final int MAX_CONSOLE_PAGE=500,MAX_JSON_BODY=8192;
    private static final ObjectMapper JSON=createMapper();
    private final InstanceRegistry registry;private final ResourceSampler sampler;private final AdminApprovalVerifier approvals;
    private final com.blockpivot.daemon.license.LicenseVerifier licenseVerifier;private final com.blockpivot.daemon.license.LicenseStore licenseStore;
    Router(InstanceRegistry registry,ResourceSampler sampler,AdminApprovalVerifier approvals){this(registry,sampler,approvals,null,null);}
    Router(InstanceRegistry registry,ResourceSampler sampler,AdminApprovalVerifier approvals,com.blockpivot.daemon.license.LicenseVerifier licenseVerifier,com.blockpivot.daemon.license.LicenseStore licenseStore){this.registry=registry;this.sampler=sampler;this.approvals=approvals;this.licenseVerifier=licenseVerifier;this.licenseStore=licenseStore;}
    private static ObjectMapper createMapper(){ObjectMapper mapper=new ObjectMapper();mapper.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);mapper.getFactory().setStreamReadConstraints(com.fasterxml.jackson.core.StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(8192).maxNumberLength(64).build());return mapper;}
    DaemonMain.Response route(HttpExchange ex)throws Exception{String path=ex.getRequestURI().getPath(),method=ex.getRequestMethod();if(!path.equals(ex.getRequestURI().getRawPath()))return error(400,"VALIDATION_FAILED","Encoded paths are not accepted");if(path.equals("/api/v1/health"))return method.equals("GET")?ok("{\"status\":\"ok\",\"protocol\":\"bp.daemon/1\"}"):methodNotAllowed();if(path.equals("/api/v1/instances"))return listInstances(method);if(path.matches("/api/v1/instances/"+INSTANCE_ID))return getInstance(method,path);if(path.equals("/api/v1/instances/create"))return createInstance(ex,method);if(path.equals("/api/v1/admin/approvals"))return issueApproval(ex,method);if(path.equals("/api/v1/metrics"))return metrics(method);if(path.equals("/api/v1/events"))return events(method,ex);if(path.equals("/api/v1/console"))return console(ex,method);if(path.matches("/api/v1/operations/"+INSTANCE_ID+"/(start|stop)"))return operation(ex,method,path);if(path.equals("/api/v1/files/list"))return fileList(ex,method);if(path.equals("/api/v1/memory/current"))return memoryCurrent(method);if(path.equals("/api/v1/frp/status"))return frpStatus(method);if(path.equals("/api/v1/license"))return license(ex,method);return error(404,"NOT_FOUND","Not found");}
    private DaemonMain.Response license(HttpExchange ex,String method)throws IOException{
        if(licenseVerifier==null||licenseStore==null)return error(503,"LICENSE_UNAVAILABLE","License public key not configured");
        if(method.equals("GET")){
            var a=licenseStore.load();
            var v=licenseStore.loadVerify();
            // 离线有效性：记录存在且其签名仍能通过（用存储的原始激活码重验）
            boolean offlineValid=false;
            if(a!=null&&v!=null&&v.raw()!=null){offlineValid=licenseVerifier.verify(v.raw()).valid();}
            var state=new com.blockpivot.daemon.license.LicenseState();
            // 在线结果：用上次持久化的结果（定期后台校验写入；无则 DISABLED 表示未启用在线）
            var online=parseOnline(v==null?null:v.onlineResult());
            java.time.Instant onlineExp=null;
            if(v!=null&&v.onlineExpiresAt()!=null){try{onlineExp=java.time.Instant.parse(v.onlineExpiresAt());}catch(Exception ignored){}}
            var d=state.evaluate(a,offlineValid,online,onlineExp,java.time.Instant.now());
            var gate=new com.blockpivot.daemon.license.FeatureGate(d);
            StringBuilder feats=new StringBuilder("{");
            boolean first=true;
            for(var f:com.blockpivot.daemon.license.FeatureGate.Feature.values()){
                if(!first)feats.append(',');
                first=false;
                feats.append('"').append(f.name()).append("\":").append(gate.allows(f));
            }
            feats.append('}');
            return ok("{\"status\":\""+d.status()+"\",\"effectiveTier\":\""+gate.effectiveTier()+"\",\"plan\":\""+DaemonMain.escape(d.plan())+"\",\"seats\":"+d.seats()
                +",\"fullFeatured\":"+d.fullFeatured()+(d.expiresAt()!=null?",\"expiresAt\":\""+d.expiresAt()+"\"":"")
                +(d.graceUntil()!=null?",\"graceUntil\":\""+d.graceUntil()+"\"":"")
                +",\"features\":"+feats
                +",\"reason\":\""+DaemonMain.escape(d.reason())+"\"}");
        }
        if(!method.equals("POST"))return methodNotAllowed();
        JsonNode n=parse(readBody(ex,MAX_JSON_BODY));
        if(!(n instanceof ObjectNode o)||o.size()!=1||!text(o,"code"))return error(400,"VALIDATION_FAILED","Invalid request");
        var result=licenseVerifier.verify(o.get("code").textValue());
        if(!result.valid())return error(400,"LICENSE_REJECTED",result.reason());
        var lc=result.license();
        try{
            var activated=new com.blockpivot.daemon.license.LicenseStore.Activated(lc.code(),lc.plan(),lc.seats(),lc.expiresAt(),java.time.Instant.now());
            licenseStore.save(new com.blockpivot.daemon.license.LicenseStore.VerifyRecord(activated,lc.raw(),null,"DISABLED",java.time.Instant.now()));
        }catch(IOException e){return error(409,"LICENSE_PERSIST_FAILED","Could not persist activation");}
        return new DaemonMain.Response(201,"{\"status\":\"ACTIVE\",\"activated\":true,\"plan\":\""+DaemonMain.escape(lc.plan())+"\",\"seats\":"+lc.seats()+",\"expiresAt\":\""+lc.expiresAt()+"\"}");
    }
    private static com.blockpivot.daemon.license.LicenseState.Online parseOnline(String value){
        if(value==null)return com.blockpivot.daemon.license.LicenseState.Online.DISABLED;
        try{return com.blockpivot.daemon.license.LicenseState.Online.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));}
        catch(IllegalArgumentException e){return com.blockpivot.daemon.license.LicenseState.Online.DISABLED;}
    }
    private DaemonMain.Response fileList(HttpExchange ex,String method)throws IOException{if(!method.equals("GET"))return methodNotAllowed();String q=ex.getRequestURI().getRawQuery();if(q==null||!q.matches("instance="+INSTANCE_ID))return error(400,"VALIDATION_FAILED","Invalid query");UUID id=UUID.fromString(q.substring(9));var i=registry.get(id);if(i==null)return error(404,"NOT_FOUND","Not found");try{var entries=java.nio.file.Files.list(i.workingDirectory());StringBuilder b=new StringBuilder("{\"files\":[");boolean first=true;try(entries){for(var p:(Iterable<java.nio.file.Path>)entries::iterator){if(!java.nio.file.Files.isRegularFile(p))continue;if(!first)b.append(',');first=false;b.append("{\"id\":\"").append(DaemonMain.escape(p.getFileName().toString())).append("\",\"sizeBytes\":").append(java.nio.file.Files.size(p)).append('}');}}return ok(b.append("]}").toString());}catch(IOException e){return error(409,"FILE_LIST_FAILED","Instance directory could not be read");}}
    private DaemonMain.Response memoryCurrent(String method){if(!method.equals("GET"))return methodNotAllowed();return ok("{\"initialMb\":1024,\"maximumMb\":2048,\"structured\":true,\"shellAssembly\":false}");}
    private DaemonMain.Response frpStatus(String method){if(!method.equals("GET"))return methodNotAllowed();return ok("{\"tunnels\":0,\"adminPort\":7400,\"tokenOnDisk\":false,\"configSource\":\"memory\"}");}
    private DaemonMain.Response listInstances(String method){if(!method.equals("GET"))return methodNotAllowed();StringBuilder b=new StringBuilder("{\"instances\":[");boolean first=true;for(var i:registry.snapshot().values()){InstanceOperations.refresh(i);if(!first)b.append(',');first=false;b.append("{\"id\":\"").append(i.id()).append("\",\"name\":\"").append(DaemonMain.escape(i.name())).append("\",\"state\":\"").append(i.lifecycle().state().name().toLowerCase()).append("\"}");}return ok(b.append("]}").toString());}
    private DaemonMain.Response getInstance(String method,String path){if(!method.equals("GET"))return methodNotAllowed();UUID id=UUID.fromString(path.substring("/api/v1/instances/".length()));var i=registry.get(id);if(i==null)return error(404,"NOT_FOUND","Not found");InstanceOperations.refresh(i);return ok("{\"id\":\""+i.id()+"\",\"name\":\""+DaemonMain.escape(i.name())+"\",\"state\":\""+i.lifecycle().state().name().toLowerCase()+"\"}");}
    private DaemonMain.Response createInstance(HttpExchange ex,String method)throws IOException{if(!method.equals("POST"))return methodNotAllowed();byte[] raw=readBody(ex,MAX_JSON_BODY);JsonNode n=parse(raw);if(!(n instanceof ObjectNode o)||o.size()!=3||!text(o,"name")||!text(o,"directory")||!text(o,"command"))return error(400,"VALIDATION_FAILED","Invalid request");String name=o.get("name").textValue(),dir=o.get("directory").textValue(),command=o.get("command").textValue();if(!approved(ex,"instance.create",digest(raw)))return approvalRequired();var i=registry.create(name,Path.of(dir),splitCommand(command));return new DaemonMain.Response(201,"{\"id\":\""+i.id()+"\",\"state\":\"stopped\"}");}
    private DaemonMain.Response issueApproval(HttpExchange ex,String method)throws IOException{if(!method.equals("POST"))return methodNotAllowed();JsonNode n=parse(readBody(ex,4096));if(!(n instanceof ObjectNode o)||o.size()!=3||!text(o,"action")||!text(o,"subjectId")||!text(o,"adminProof"))return error(400,"VALIDATION_FAILED","Invalid request");String action=o.get("action").textValue(),subject=o.get("subjectId").textValue(),proof=o.get("adminProof").textValue();if(!action.matches("instance\\.(create|start|stop)|console\\.input")||!subject.matches("[0-9a-f]{64}"))return error(400,"VALIDATION_FAILED","Unsupported action or subject");byte[] expected=null,supplied=null;boolean valid=false;try{expected=decodeSecret(System.getenv("BP_DAEMON_ADMIN_PROOF"));supplied=decodeSecret(proof);valid=expected.length>=32&&java.security.MessageDigest.isEqual(expected,supplied);}catch(RuntimeException ignored){}finally{if(expected!=null)java.util.Arrays.fill(expected,(byte)0);if(supplied!=null)java.util.Arrays.fill(supplied,(byte)0);}if(!valid)return error(403,"AUTH_DENIED","Administrator authentication required");UUID id=UUID.randomUUID();String token=approvals.issue(action,subject,id);return new DaemonMain.Response(201,"{\"approvalId\":\""+id+"\",\"proof\":\""+token+"\",\"expiresInSeconds\":120}");}
    private DaemonMain.Response metrics(String method){if(!method.equals("GET"))return methodNotAllowed();var samples=sampler.snapshot();StringBuilder b=new StringBuilder("{\"samples\":[");for(int n=0;n<samples.size();n++){var s=samples.get(n);if(n>0)b.append(',');b.append("{\"at\":\"").append(s.at()).append("\",\"heapUsedBytes\":").append(s.heapUsedBytes()).append(",\"heapCommittedBytes\":").append(s.heapCommittedBytes()).append(",\"activeThreads\":").append(s.activeThreads());if(s.tps()!=null)b.append(",\"tps\":").append(s.tps());b.append('}');}return ok(b.append("]}").toString());}
    private DaemonMain.Response console(HttpExchange ex,String method)throws IOException{if(method.equals("POST")){JsonNode n=parse(readBody(ex,MAX_JSON_BODY));if(!(n instanceof ObjectNode o)||o.size()!=2||!text(o,"instanceId")||!text(o,"line"))return error(400,"VALIDATION_FAILED","Invalid request");String idText=o.get("instanceId").textValue(),line=o.get("line").textValue();UUID id;try{id=UUID.fromString(idText);}catch(IllegalArgumentException e){return error(400,"VALIDATION_FAILED","Invalid instance id");}var i=registry.get(id);if(i==null)return error(404,"NOT_FOUND","Not found");if(!approved(ex,"console.input",digest(idText+"\n"+line)))return approvalRequired();return i.process().writeConsole(line)?new DaemonMain.Response(202,"{\"accepted\":true}"):error(409,"INSTANCE_NOT_RUNNING","Instance is not running");}
        if(!method.equals("GET"))return methodNotAllowed();String q=ex.getRequestURI().getRawQuery();if(q==null||q.length()>160||!q.matches("instance="+INSTANCE_ID+"(&after=[0-9]{1,19})?(&limit=[0-9]{1,3})?"))return error(400,"VALIDATION_FAILED","Invalid query");int amp=q.indexOf('&');UUID id=UUID.fromString(q.substring(9,amp<0?q.length():amp));var i=registry.get(id);if(i==null)return error(404,"NOT_FOUND","Not found");long after=0;int limit=100;try{for(String p:q.split("&")){if(p.startsWith("after="))after=Long.parseLong(p.substring(6));if(p.startsWith("limit="))limit=Integer.parseInt(p.substring(6));}}catch(NumberFormatException e){return error(400,"VALIDATION_FAILED","Invalid pagination");}if(after<0||limit<1||limit>MAX_CONSOLE_PAGE)return error(400,"VALIDATION_FAILED","Invalid pagination");List<com.blockpivot.daemon.core.ConsoleRingBuffer.Line> lines=i.console().after(after,limit);StringBuilder b=new StringBuilder("{\"lines\":[");for(int n=0;n<lines.size();n++){var l=lines.get(n);if(n>0)b.append(',');b.append("{\"seq\":").append(l.sequence()).append(",\"at\":\"").append(DaemonMain.escape(l.at().toString())).append("\",\"stream\":\"").append(l.stream()).append("\",\"text\":\"").append(DaemonMain.escape(l.text())).append("\"}");}return ok(b.append("]}").toString());}
    private DaemonMain.Response events(String method,HttpExchange ex){if(!method.equals("GET"))return methodNotAllowed();var events=registry.events();if(events==null)return error(404,"NOT_FOUND","Not found");String q=ex.getRequestURI().getRawQuery();long after=0;if(q!=null&&!q.isEmpty()){if(!q.matches("after=[0-9]{1,19}"))return error(400,"VALIDATION_FAILED","Invalid query");try{after=Long.parseLong(q.substring(6));}catch(NumberFormatException e){return error(400,"VALIDATION_FAILED","Invalid query");}if(after<0)return error(400,"VALIDATION_FAILED","Invalid query");}StringBuilder b=new StringBuilder("{\"latestSequence\":").append(events.latestSequence()).append(",\"events\":[");boolean first=true;for(var e:events.sinceSequence(after)){if(!first)b.append(',');first=false;b.append("{\"sequence\":").append(e.sequence()).append(",\"kind\":\"").append(e.kind().name()).append("\",\"instanceId\":\"").append(e.instanceId()).append("\",\"at\":\"").append(e.at()).append("\"");if(e.detail()!=null)b.append(",\"detail\":\"").append(DaemonMain.escape(e.detail())).append("\"");b.append('}');}return ok(b.append("]}").toString());}
    private DaemonMain.Response operation(HttpExchange ex,String method,String path)throws Exception{if(!method.equals("POST"))return methodNotAllowed();String[] p=path.split("/");String idText=p[4],action="instance."+p[5];UUID id=UUID.fromString(idText);var i=registry.get(id);if(i==null)return error(404,"NOT_FOUND","Not found");if(!approved(ex,action,digest(action+"\n"+idText)))return approvalRequired();try{if(p[5].equals("start"))InstanceOperations.start(i);else InstanceOperations.stop(i,30);}catch(IllegalStateException e){return error(409,"INSTANCE_STATE_CONFLICT","Operation is not allowed in the current instance state");}catch(IOException e){return error(409,"INSTANCE_OPERATION_FAILED","Instance process could not be started");}return new DaemonMain.Response(202,"{\"instanceId\":\""+i.id()+"\",\"state\":\""+i.lifecycle().state().name().toLowerCase()+"\"}");}
    private boolean approved(HttpExchange ex,String action,String subject){try{return approvals.verifyAndConsume(ex.getRequestHeaders().getFirst("X-BP-Approval-Proof"),action,subject,UUID.fromString(ex.getRequestHeaders().getFirst("X-BP-Approval-Id")));}catch(RuntimeException e){return false;}}
    private static boolean text(ObjectNode o,String k){return o.hasNonNull(k)&&o.get(k).isTextual();}private static byte[] readBody(HttpExchange ex,int max)throws IOException{byte[] b=ex.getRequestBody().readNBytes(max+1);if(b.length>max)throw new IllegalArgumentException("Request too large");return b;}private static JsonNode parse(byte[] b){try{return JSON.readTree(b);}catch(IOException e){return null;}}
    private static String digest(String s){return digest(s.getBytes(StandardCharsets.UTF_8));}private static String digest(byte[] b){try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
    static List<String> splitCommand(String s){List<String> r=new ArrayList<>();int p=0;while(p<s.length()){while(p<s.length()&&Character.isWhitespace(s.charAt(p)))p++;if(p>=s.length())break;int start=p;if(s.charAt(p)=='"'||s.charAt(p)=='\''){char q=s.charAt(p++);int end=s.indexOf(q,p);if(end<0)throw new IllegalArgumentException("Invalid command quoting");r.add(s.substring(p,end));p=end+1;if(p<s.length()&&!Character.isWhitespace(s.charAt(p)))throw new IllegalArgumentException("Invalid command separator");}else{while(p<s.length()&&!Character.isWhitespace(s.charAt(p)))p++;r.add(s.substring(start,p));}if(r.size()>32)throw new IllegalArgumentException("Invalid command");}if(r.isEmpty())throw new IllegalArgumentException("Invalid command");return List.copyOf(r);}
    private static byte[] decodeSecret(String s){if(s==null||s.length()>512)throw new IllegalArgumentException();byte[] bytes=java.util.Base64.getUrlDecoder().decode(s);if(bytes.length>64){java.util.Arrays.fill(bytes,(byte)0);throw new IllegalArgumentException();}return bytes;}
    private static DaemonMain.Response approvalRequired(){return error(403,"ADMIN_CONFIRMATION_REQUIRED","Approval required");}private static DaemonMain.Response methodNotAllowed(){return error(405,"METHOD_NOT_ALLOWED","Method not allowed");}private static DaemonMain.Response ok(String s){return new DaemonMain.Response(200,s);}private static DaemonMain.Response error(int status,String code,String msg){return new DaemonMain.Response(status,"{\"code\":\""+code+"\",\"message\":\""+msg+"\",\"traceId\":\""+UUID.randomUUID()+"\"}");}
}
