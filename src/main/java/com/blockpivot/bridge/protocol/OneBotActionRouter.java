package com.blockpivot.bridge.protocol;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 正向/反向 WebSocket 共用的 action 分发器：按 echo 配对请求与响应。
 *
 * <p>长连接并发下多个 action 可能同时在途，echo 是唯一配对键。
 * 缺 echo 或重复 echo 的帧在这里被拒绝，不进业务层。
 * 连接级路由（反向 WS 不串线）由每个连接持有独立 Router 实例保证。
 */
public final class OneBotActionRouter {

    public static final long DEFAULT_TIMEOUT_MILLIS = 15_000;

    private final long timeoutMillis;
    private final Map<String, CompletableFuture<OneBotActionResponse>> inFlight = new ConcurrentHashMap<>();

    public OneBotActionRouter() {
        this(DEFAULT_TIMEOUT_MILLIS);
    }

    public OneBotActionRouter(long timeoutMillis) {
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeout must be positive");
        this.timeoutMillis = timeoutMillis;
    }

    /** 注册一个待响应的 echo；重复注册视为协议错误。 */
    public CompletableFuture<OneBotActionResponse> register(String echo) {
        Objects.requireNonNull(echo, "echo");
        if (echo.isBlank()) throw new IllegalArgumentException("echo is blank");
        var future = new CompletableFuture<OneBotActionResponse>();
        if (inFlight.putIfAbsent(echo, future) != null) {
            throw new IllegalStateException("duplicate echo in flight: " + echo);
        }
        return future;
    }

    /** 收到响应帧：投递给等待者；无等待者的响应被丢弃（对端乱序/超时后补发）。 */
    public boolean complete(OneBotActionResponse response) {
        Objects.requireNonNull(response, "response");
        CompletableFuture<OneBotActionResponse> future = inFlight.remove(response.echo());
        if (future == null) return false;
        return future.complete(response);
    }

    /** 同步等待某个 echo 的响应，超时抛出。 */
    public OneBotActionResponse await(String echo) throws InterruptedException, TimeoutException {
        Objects.requireNonNull(echo, "echo");
        CompletableFuture<OneBotActionResponse> future = inFlight.get(echo);
        if (future == null) throw new IllegalArgumentException("no such in-flight echo: " + echo);
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException failed) {
            throw new IllegalStateException("action future failed", failed.getCause());
        } catch (TimeoutException timeout) {
            inFlight.remove(echo, future);
            throw timeout;
        }
    }

    /** 关闭时清空在途请求，等待者收到 failed，避免无限悬挂。 */
    public void close() {
        inFlight.forEach((echo, future) ->
            future.complete(OneBotActionResponse.failed(echo, 12001)));
        inFlight.clear();
    }

    public int inFlightCount() {
        return inFlight.size();
    }
}
