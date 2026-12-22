import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single-file runnable smoke client (no external dependencies):
 *   java scripts/WebSocketSmoke.java
 * Environment: BASE_URL (default ws://localhost:8080), TENANT_ID, ACCESS_KEY.
 */
public class WebSocketSmoke {

    public static void main(String[] args) throws Exception {
        String base = System.getenv().getOrDefault("BASE_URL", "ws://localhost:8080");
        String tenant = System.getenv().getOrDefault("TENANT_ID", "t-10001");
        String key = System.getenv().getOrDefault("ACCESS_KEY", "ak_live_demo_10001_primary");
        String uri = base + "/v1/agent/ws?agent_id=support-bot&input=hello&model=gpt-4o-mini";
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger frames = new AtomicInteger();
        AtomicInteger exit = new AtomicInteger(0);

        WebSocket.Listener listener = new WebSocket.Listener() {
            private final StringBuilder buffer = new StringBuilder();

            @Override
            public void onOpen(WebSocket webSocket) {
                webSocket.request(1);
                webSocket.sendText("{\"input\":\"hello\"}", true);
            }

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                buffer.append(data);
                if (last) {
                    String frame = buffer.toString();
                    buffer.setLength(0);
                    int count = frames.incrementAndGet();
                    if (frame.contains("usage")) {
                        System.out.println("WEBSOCKET_SMOKE_OK frames=" + count + " usage_frame=true");
                        webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "done");
                        done.countDown();
                    } else if (frame.contains("error")) {
                        System.out.println("WEBSOCKET_SMOKE_FAIL error_frame=" + frame);
                        exit.set(2);
                        webSocket.abort();
                        done.countDown();
                    }
                }
                webSocket.request(1);
                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                System.out.println("WEBSOCKET_SMOKE_FAIL " + error.getMessage());
                exit.set(1);
                done.countDown();
            }
        };

        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .header("X-Tenant-Id", tenant)
                .header("X-Access-Key", key)
                .buildAsync(URI.create(uri), listener)
                .get(10, TimeUnit.SECONDS);
        try {
            if (!done.await(10, TimeUnit.SECONDS)) {
                System.out.println("WEBSOCKET_SMOKE_FAIL timeout frames=" + frames.get());
                exit.set(3);
            }
        } finally {
            ws.abort();
        }
        System.exit(exit.get());
    }
}
