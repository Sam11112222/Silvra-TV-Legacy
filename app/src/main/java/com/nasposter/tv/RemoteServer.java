package com.nasposter.tv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD;

/**
 * HTTP JSON-RPC ({@code POST /jsonrpc}) and WebSocket ({@code /jsonrpc/ws}) server of the remote receiver
 * (PROTOCOL.md §2.4). Only answers devices on the local network. Started and stopped by {@link RemoteService}.
 */
final class RemoteServer extends NanoWSD implements RemoteBridge.Listener {

    private static final String TAG = "RemoteServer";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_BODY = 2 * 1024 * 1024;
    private static final int SOCKET_TIMEOUT_MS = 60_000;   // phones ping every 15 s
    private static final String JSON = "application/json; charset=utf-8";

    private final RemoteRpc rpc;
    private final Set<Socket> sockets = new CopyOnWriteArraySet<>();
    private final java.util.concurrent.ExecutorService sender = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable progress = new Runnable() {
        @Override public void run() { sendProgress(); }
    };
    private volatile boolean running;

    RemoteServer(Context app, RemotePairing pairing, int port) {
        super(port);
        rpc = new RemoteRpc(app, pairing, this);
    }

    RemoteRpc rpc() {
        return rpc;
    }

    void startServer() throws IOException {
        start(SOCKET_TIMEOUT_MS, true);
        running = true;
        main.post(progress);
    }

    void stopServer() {
        running = false;
        main.removeCallbacks(progress);
        final java.util.List<Socket> open = new java.util.ArrayList<>(sockets);
        sockets.clear();
        try {
            sender.execute(new Runnable() {
                @Override public void run() {
                    for (Socket s : open) {
                        try {
                            s.close(NanoWSD.WebSocketFrame.CloseCode.GoingAway, "service stopped", false);
                        } catch (Throwable ignored) {
                            // closing anyway
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
            // already shut down
        }
        sender.shutdown();
        stop();
    }

    // ------------------------------------------------------------------ HTTP

    @Override public Response serve(IHTTPSession session) {
        try {
            if (!isLocal(session.getRemoteIpAddress())) {
                return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Local network only");
            }
            if (isWebsocketRequested(session) && !"/jsonrpc/ws".equals(session.getUri())) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found");
            }
            return super.serve(session);
        } catch (Throwable t) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Error");
        }
    }

    @Override protected Response serveHttp(IHTTPSession session) {
        try {
            if (!"/jsonrpc".equals(session.getUri())) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found");
            }
            if (session.getMethod() != Method.POST) {
                Response r = newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "Use POST");
                r.addHeader("Allow", "POST");
                return r;
            }
            Map<String, String> headers = session.getHeaders();
            String len = headers.get("content-length");
            long n;
            try {
                n = len == null ? -1 : Long.parseLong(len.trim());
            } catch (NumberFormatException e) {
                n = -1;
            }
            if (n < 0) return newFixedLengthResponse(Response.Status.BAD_REQUEST, "text/plain", "Content-Length required");
            if (n > MAX_BODY) return newFixedLengthResponse(Response.Status.PAYLOAD_TOO_LARGE, "text/plain", "Too large");
            String body = new String(readExactly(session.getInputStream(), (int) n), UTF8);
            String auth = headers.get("authorization");
            String bearer = auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7) ? auth.substring(7).trim() : null;
            String out = rpc.handle(body, new RemoteRpc.Client(), bearer);
            if (out == null) return newFixedLengthResponse(Response.Status.NO_CONTENT, JSON, "");
            return newFixedLengthResponse(Response.Status.OK, JSON, out);
        } catch (Throwable t) {
            return newFixedLengthResponse(Response.Status.OK, JSON, RemoteRpc.error(null, RpcParams.INTERNAL_ERROR, "Internal error"));
        }
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(n, 64 * 1024));
        byte[] buf = new byte[8192];
        int left = n;
        while (left > 0) {
            int r = in.read(buf, 0, Math.min(buf.length, left));
            if (r < 0) throw new IOException("body truncated");
            out.write(buf, 0, r);
            left -= r;
        }
        return out.toByteArray();
    }

    /** RFC 1918, link-local, loopback and IPv6 unique-local addresses only. */
    static boolean isLocal(String ip) {
        if (ip == null) return false;
        try {
            InetAddress a = InetAddress.getByName(ip);
            if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
            byte[] b = a.getAddress();
            return b.length == 16 && (b[0] & 0xFE) == 0xFC;    // fc00::/7
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ WebSocket

    @Override protected WebSocket openWebSocket(IHTTPSession handshake) {
        return new Socket(handshake);
    }

    private final class Socket extends WebSocket {
        final RemoteRpc.Client client = new RemoteRpc.Client();

        Socket(IHTTPSession handshake) {
            super(handshake);
        }

        @Override protected void onOpen() {
            sockets.add(this);
        }

        @Override protected void onClose(WebSocketFrame.CloseCode code, String reason, boolean byRemote) {
            sockets.remove(this);
        }

        @Override protected void onMessage(WebSocketFrame frame) {
            try {
                String text = frame.getTextPayload();
                if (text == null || text.length() > MAX_BODY) return;
                String out = rpc.handle(text, client, null);
                if (out != null) send(out);
            } catch (Throwable t) {
                Log.w(TAG, "websocket message failed: " + t.getMessage());
            }
        }

        @Override protected void onPong(WebSocketFrame pong) {
            // keep-alive only
        }

        @Override protected void onException(IOException e) {
            sockets.remove(this);
        }
    }

    // ------------------------------------------------------------------ notifications (PROTOCOL.md §2.7)

    void broadcast(String method, JSONObject data) {
        if (sockets.isEmpty()) return;
        String msg;
        try {
            msg = new JSONObject().put("jsonrpc", "2.0").put("method", method)
                    .put("params", new JSONObject().put("data", data).put("sender", "silvra")).toString();
        } catch (Throwable t) {
            return;
        }
        final String text = msg;
        try {
            // Never write to sockets on the main thread (players and the progress tick call this from there).
            sender.execute(new Runnable() {
                @Override public void run() {
                    for (Socket s : sockets) {
                        if (!s.client.authed) continue;
                        try {
                            s.send(text);
                        } catch (Throwable t) {
                            sockets.remove(s);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
            // server is stopping
        }
    }

    private JSONObject itemData() {
        try {
            RemoteBridge.Player p = RemoteBridge.current();
            if (p == null) return new JSONObject();
            JSONObject item = RemoteRpc.itemJson(p).getJSONObject("item");
            return new JSONObject().put("item", item).put("player", new JSONObject().put("playerid", 1).put("speed", p.isPlaying() ? 1 : 0));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    @Override public void onPlay() {
        broadcast("Player.OnPlay", itemData());
    }

    @Override public void onPause() {
        broadcast("Player.OnPause", itemData());
    }

    @Override public void onResume() {
        broadcast("Player.OnResume", itemData());
    }

    @Override public void onStop(boolean end) {
        try {
            broadcast("Player.OnStop", itemData().put("end", end));
        } catch (Throwable ignored) {
            // nothing to send
        }
    }

    @Override public void onSeek(long positionMs) {
        try {
            broadcast("Player.OnSeek", new JSONObject().put("player",
                    new JSONObject().put("playerid", 1).put("time", RpcParams.time(positionMs)).put("seekoffset", RpcParams.time(0))));
        } catch (Throwable ignored) {
            // nothing to send
        }
    }

    @Override public void onAVChange() {
        broadcast("Player.OnAVChange", new JSONObject());
    }

    /** Once per second while playing and a paired phone is connected. Runs on the main thread. */
    private void sendProgress() {
        if (!running) return;
        try {
            RemoteBridge.Player p = RemoteBridge.current();
            if (p != null && p.isPlaying() && !sockets.isEmpty()) {
                long pos = p.position(), dur = p.duration();
                broadcast("Silvra.OnProgress", new JSONObject()
                        .put("time", RpcParams.time(pos)).put("totaltime", RpcParams.time(dur))
                        .put("percentage", dur > 0 ? pos * 100.0 / dur : 0).put("speed", 1)
                        .put("position", p.queuePosition()));
            }
        } catch (Throwable ignored) {
            // next tick
        }
        main.postDelayed(progress, 1000);
    }
}
