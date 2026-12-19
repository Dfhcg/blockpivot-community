package com.blockpivot.daemon.http;

import com.blockpivot.bridge.protocol.BridgeCapabilities;
import com.blockpivot.bridge.protocol.BridgeHandshakeService;
import com.blockpivot.bridge.protocol.BridgeProtocolException;
import com.blockpivot.bridge.protocol.BridgeSchemas;
import com.blockpivot.bridge.protocol.HeartbeatRequest;
import com.blockpivot.bridge.protocol.HelloRequest;
import com.blockpivot.bridge.protocol.HelloResponse;
import com.blockpivot.bridge.protocol.LoaderKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Loader-neutral bridge HTTP endpoints; plugin credentials must be provided separately from hello. */
final class BridgeRouter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BODY = 16384;
    private final BridgeHandshakeService handshakes;
    private final Set<String> pluginKeys;

    BridgeRouter(BridgeHandshakeService handshakes, Set<String> pluginKeys) {
        this.handshakes = handshakes;
        this.pluginKeys = pluginKeys == null ? Set.of() : Set.copyOf(pluginKeys);
    }

    /** Returns null when the path is not a bridge route. */
    DaemonMain.Response route(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (!path.equals(ex.getRequestURI().getRawPath())) return error(400, "VALIDATION_FAILED", "Encoded paths are not accepted");
        if (!path.equals("/bridge/v1/hello") && !path.equals("/bridge/v1/heartbeat")) return null;
        if (!"POST".equals(ex.getRequestMethod())) return error(405, "METHOD_NOT_ALLOWED", "Method not allowed");
        String key = ex.getRequestHeaders().getFirst("X-BP-Bridge-Key");
        if (pluginKeys.isEmpty() || key == null || pluginKeys.stream().noneMatch(k -> java.security.MessageDigest.isEqual(k.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8)))) return error(401, "AUTH_DENIED", "Unauthorized");
        JsonNode node = parse(ex);
        if (!(node instanceof ObjectNode o) || !hasExpectedFields(path, o)) return error(400, "VALIDATION_FAILED", "Invalid request");
        try {
            if (path.equals("/bridge/v1/hello")) {
                HelloRequest request = new HelloRequest(text(o, "schema"), UUID.fromString(text(o, "pluginInstanceId")), LoaderKind.parse(text(o, "loader")), text(o, "minecraftVersion"), text(o, "bridgeVersion"), capabilities(o.get("capabilities")), o.path("protocolMajor").asInt(-1));
                HelloResponse response = handshakes.hello(request);
                return ok("{\"sessionId\":\"" + response.sessionId() + "\",\"serverTime\":\"" + response.serverTime() + "\",\"heartbeatSeconds\":" + response.heartbeatSeconds() + ",\"leaseExpiresAt\":\"" + response.leaseExpiresAt() + "\",\"maxMessageBytes\":" + response.maxMessageBytes() + ",\"protocolMajor\":" + BridgeSchemas.PROTOCOL_MAJOR + ",\"grantedCapabilities\":[" + quoted(response.grantedCapabilities()) + "]}");
            }
            HeartbeatRequest heartbeat = new HeartbeatRequest(text(o, "schema"), UUID.fromString(text(o, "sessionId")), o.path("counter").asLong(-1), text(o, "capabilityDigest"), parseInstant(text(o, "sentAt")));
            return handshakes.heartbeat(heartbeat) ? ok("{\"accepted\":true}") : error(409, "LEASE_REJECTED", "Heartbeat rejected");
        } catch (BridgeProtocolException e) {
            return error(409, e.code(), "Bridge protocol rejected");
        } catch (IllegalArgumentException | DateTimeParseException e) {
            return error(400, "VALIDATION_FAILED", "Invalid request");
        }
    }

    private static JsonNode parse(HttpExchange ex) { try { byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY + 1); if (raw.length > MAX_BODY) return null; return JSON.readTree(raw); } catch (Exception e) { return null; } }
    private static boolean hasExpectedFields(String path, ObjectNode o) {
        String[] fields = path.equals("/bridge/v1/hello")
                ? new String[]{"schema","pluginInstanceId","loader","minecraftVersion","bridgeVersion","capabilities","protocolMajor"}
                : new String[]{"schema","sessionId","counter","capabilityDigest","sentAt"};
        if (o.size() != fields.length) return false;
        for (String f : fields) if (o.get(f) == null) return false;
        return true;
    }
    private static String text(ObjectNode o, String name) { JsonNode v = o.get(name); if (v == null || !v.isTextual()) throw new IllegalArgumentException("Missing field"); return v.asText(); }
    private static Instant parseInstant(String value) { return Instant.parse(value); }
    private static Set<String> capabilities(JsonNode node) { if (node == null || !node.isArray() || node.size() > 32) throw new IllegalArgumentException("Invalid capabilities"); Set<String> out = new HashSet<>(); for (JsonNode n : node) { if (!n.isTextual() || !BridgeCapabilities.allowed(n.asText())) throw new IllegalArgumentException("Unsupported capability"); out.add(n.asText()); } return out; }
    private static String quoted(Set<String> values) { return values.stream().sorted().map(v -> "\"" + v + "\"").collect(java.util.stream.Collectors.joining(",")); }
    private static DaemonMain.Response ok(String body) { return new DaemonMain.Response(200, body); }
    private static DaemonMain.Response error(int status, String code, String message) { return new DaemonMain.Response(status, "{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"traceId\":\"" + UUID.randomUUID() + "\"}"); }
}
