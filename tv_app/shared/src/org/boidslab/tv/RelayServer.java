package org.boidslab.tv;

// A line-for-line-in-spirit Java port of relay.js: static file server +
// WebSocket message relay, one class, zero dependencies. Inside the TV apps
// it serves the WebView's own assets to every browser on the LAN and relays
// ws://<tv>:<port>/ws/<room>; on a desktop JVM (DesktopRelayMain) the same
// class passes the same test suite as relay.js. The relay is dumb on
// purpose: it forwards every message to every *other* socket in the same
// room and understands nothing about the protocol. The model stays the
// single source of truth (docs/instrument-protocol.md).

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RelayServer {

    /** Where static files come from: Android assets in the apps, plain directories on desktop. */
    public interface Assets {
        byte[] open(String path);   // null = not found
    }

    private static final int MAX_MSG = 64 * 1024 * 1024;
    // A peer that stops reading — a phone that slept, or one that walked off
    // the network without saying goodbye — must never slow the room down, let
    // alone stop it. So every peer owns an outbound queue and a thread to drain
    // it: the only thread allowed to wait on a socket is that socket's own. The
    // model may be alone on a wall for months with no phone in the building;
    // nothing a remote does, including vanishing, is allowed to reach it.
    //
    // PEER_BACKLOG is a memory bound, not a verdict — a frame of any size is
    // always accepted into an empty queue, so a tablet pulling a large run file
    // is never punished for being slow. What actually costs a peer its seat is
    // going quiet in both directions at once: see Peer.gone().
    private static final int PEER_BACKLOG = (int) tune("boids.relay.backlog", 8 * 1024 * 1024);
    private static final int PEER_FRAMES = 4096;   // secondary guard against a flood of tiny frames
    private static final int CHUNK = 64 * 1024;    // write granularity, so draining is observable
    private static final long PING_MS = tune("boids.relay.pingMs", 5000);
    private static final long SILENT_MS = tune("boids.relay.silentMs", 20000);
    private static final long HANDSHAKE_MS = tune("boids.relay.handshakeMs", 10000);
    private static final byte[] PING = encodeFrame(new byte[0], 9);
    private static final Pattern WS_PATH = Pattern.compile("^/ws/([\\w-]{1,32})$");
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put(".html", "text/html; charset=utf-8");
        MIME.put(".js", "text/javascript; charset=utf-8");
        MIME.put(".css", "text/css; charset=utf-8");
        MIME.put(".md", "text/plain; charset=utf-8");
        MIME.put(".json", "application/json");
        MIME.put(".png", "image/png");
        MIME.put(".svg", "image/svg+xml");
    }

    /** Tunable only so the suites can turn the knobs down; the apps take the defaults. */
    private static long tune(String prop, long fallback) {
        try { return Long.parseLong(System.getProperty(prop)); }
        catch (Exception e) { return fallback; }
    }

    private final Assets assets;
    private final String indexPath;   // what "/" serves (or redirects to, if it has a query)
    private final Map<String, Set<Peer>> rooms = new ConcurrentHashMap<>();
    private ServerSocket server;
    private Thread acceptor;
    private int boundPort = -1;

    public RelayServer(Assets assets, String indexPath) {
        this.assets = assets;
        this.indexPath = indexPath == null ? "/index.html" : indexPath;
    }

    /** Bind the first free port in [port, port+9]; returns the bound port. */
    public synchronized int start(int port) throws IOException {
        IOException last = null;
        for (int p = port; p < port + 10; p++) {
            try { server = new ServerSocket(p); last = null; break; }
            catch (IOException e) { last = e; }
        }
        if (last != null) throw last;
        boundPort = server.getLocalPort();
        acceptor = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    Thread t = new Thread(() -> serve(s));
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) { break; }
            }
        }, "relay-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        return boundPort;
    }

    public synchronized void stop() {
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        for (Set<Peer> peers : rooms.values())
            for (Peer p : peers) p.destroy();
        rooms.clear();
    }

    public int port() { return boundPort; }

    // ---- per-connection ----------------------------------------------------

    private void serve(Socket sock) {
        try {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout((int) HANDSHAKE_MS);   // speculative connections that never speak
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            String head = readHead(in);
            if (head == null) { sock.close(); return; }
            String[] lines = head.split("\r\n");
            String[] req = lines[0].split(" ");
            if (req.length < 2) { sock.close(); return; }
            String target = req[1];
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) headers.put(lines[i].substring(0, c).trim().toLowerCase(),
                                       lines[i].substring(c + 1).trim());
            }
            Matcher ws = WS_PATH.matcher(target);
            String key = headers.get("sec-websocket-key");
            if (ws.matches() && key != null) websocket(sock, in, out, ws.group(1), key);
            else { httpReply(out, target); sock.close(); }
        } catch (Exception e) {
            try { sock.close(); } catch (IOException ignored) {}
        }
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int state = 0;   // counts through \r\n\r\n
        while (b.size() < 16384) {
            int c = in.read();
            if (c < 0) return null;
            b.write(c);
            if (c == '\r' && (state == 0 || state == 2)) state++;
            else if (c == '\n' && (state == 1 || state == 3)) state++;
            else state = 0;
            if (state == 4) return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        return null;
    }

    // ---- static files --------------------------------------------------------

    private void httpReply(OutputStream out, String target) throws IOException {
        String path;
        try {
            int q = target.indexOf('?');
            path = java.net.URLDecoder.decode(q >= 0 ? target.substring(0, q) : target, "UTF-8");
        } catch (Exception e) { simple(out, "400 Bad Request", ""); return; }
        if (path.equals("/")) {
            if (indexPath.indexOf('?') >= 0) {   // a paired start page: redirect so the URL bar shows it
                out.write(("HTTP/1.1 302 Found\r\nLocation: " + indexPath +
                           "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                          .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            }
            path = indexPath;
        }
        if (path.contains("..")) { simple(out, "403 Forbidden", ""); return; }
        byte[] data = assets.open(path.startsWith("/") ? path.substring(1) : path);
        if (data == null) { simple(out, "404 Not Found", "not found"); return; }
        int dot = path.lastIndexOf('.');
        String mime = dot >= 0 ? MIME.get(path.substring(dot).toLowerCase()) : null;
        if (mime == null) mime = "application/octet-stream";
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + mime +
                   "\r\nContent-Length: " + data.length + "\r\nConnection: close\r\n\r\n")
                  .getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.flush();
    }

    private static void simple(OutputStream out, String status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: text/plain\r\nContent-Length: " +
                   b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write(b);
        out.flush();
    }

    // ---- websocket relay -----------------------------------------------------

    private static final class Peer {
        final Socket sock;
        final OutputStream out;
        final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(PEER_FRAMES);
        final AtomicInteger queued = new AtomicInteger();   // bytes waiting to go out
        volatile long lastHeard = System.currentTimeMillis();   // bytes arrived from the peer
        volatile long lastDrain = System.currentTimeMillis();   // real bytes left for the peer
        volatile boolean alive = true;

        Peer(Socket s, OutputStream o) {
            sock = s; out = o;
            Thread writer = new Thread(this::drain, "relay-write");
            writer.setDaemon(true);
            writer.start();
        }

        /** Hand off a frame. Never blocks: a peer that cannot keep up loses its seat. */
        void send(byte[] frame) {
            if (!alive) return;
            if (queued.get() > PEER_BACKLOG) { destroy(); return; }   // already miles behind
            queued.addAndGet(frame.length);
            if (!queue.offer(frame)) destroy();
        }

        /** A socket's own thread is the only one allowed to wait on it. */
        private void drain() {
            try {
                while (alive) {
                    byte[] frame = queue.poll(PING_MS, TimeUnit.MILLISECONDS);
                    if (frame == null) { out.write(PING); out.flush(); continue; }   // prove it is still there
                    queued.addAndGet(-frame.length);
                    // In chunks, so a peer hauling a large run file over slow
                    // wifi keeps proving it is draining, one piece at a time.
                    for (int off = 0; off < frame.length; off += CHUNK) {
                        out.write(frame, off, Math.min(CHUNK, frame.length - off));
                        out.flush();
                        lastDrain = System.currentTimeMillis();
                    }
                }
            } catch (Exception e) { /* socket gone, or closed out from under us */ }
            destroy();
        }

        /**
         * Gone, as opposed to merely behind. A peer that is slow but alive keeps
         * bytes moving one way or the other: a busy tablet drains what we send it,
         * an idle phone answers our pings. Only when neither has happened for
         * SILENT_MS is nobody home. Silence alone would not do — pings queue up
         * behind whatever we are already sending, so a peer hauling a large run
         * file cannot answer one until it has caught up.
         */
        boolean gone() {
            long now = System.currentTimeMillis();
            return now - lastHeard > SILENT_MS && now - lastDrain > SILENT_MS;
        }

        void destroy() {
            alive = false;
            try { sock.close(); } catch (IOException ignored) {}   // also unblocks a stuck write
        }
    }

    private void websocket(Socket sock, InputStream in, OutputStream out, String room, String key)
            throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        String accept = Base64.getEncoder().encodeToString(
                sha1.digest((key + WS_GUID).getBytes(StandardCharsets.ISO_8859_1)));
        out.write(("HTTP/1.1 101 Switching Protocols\r\n" +
                   "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                   "Sec-WebSocket-Accept: " + accept + "\r\n\r\n")
                  .getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        sock.setSoTimeout((int) PING_MS);   // wake often enough to notice a peer that went quiet
        Set<Peer> peers = rooms.computeIfAbsent(room, r -> new CopyOnWriteArraySet<>());
        Peer me = new Peer(sock, out);
        peers.add(me);

        int fragOp = -1;
        List<byte[]> fragParts = new ArrayList<>();
        try {
            while (me.alive) {
                int b0 = nextFrame(in, me);
                if (b0 < 0) break;
                int b1 = mustRead(in, me);
                boolean fin = (b0 & 0x80) != 0;
                int op = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126) len = ((long) mustRead(in, me) << 8) | mustRead(in, me);
                else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | mustRead(in, me);
                }
                if (len > MAX_MSG || len < 0) break;
                byte[] mask = null;
                if (masked) {
                    mask = new byte[4];
                    readFully(in, mask, me);
                }
                byte[] payload = new byte[(int) len];
                readFully(in, payload, me);
                if (mask != null)
                    for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];

                if (op == 8) break;
                else if (op == 9) me.send(encodeFrame(payload, 10));
                else if (op == 10) { /* pong */ }
                else if (op == 1 || op == 2) {
                    if (fin) deliver(peers, me, payload, op);
                    else { fragOp = op; fragParts.clear(); fragParts.add(payload); }
                } else if (op == 0) {
                    if (fragOp < 0) break;   // stray continuation
                    fragParts.add(payload);
                    if (fin) {
                        int total = 0;
                        for (byte[] part : fragParts) total += part.length;
                        if (total > MAX_MSG) break;
                        byte[] whole = new byte[total];
                        int off = 0;
                        for (byte[] part : fragParts) {
                            System.arraycopy(part, 0, whole, off, part.length);
                            off += part.length;
                        }
                        deliver(peers, me, whole, fragOp);
                        fragOp = -1;
                        fragParts.clear();
                    }
                }
            }
        } finally {
            peers.remove(me);
            me.destroy();
            rooms.computeIfPresent(room, (r, set) -> set.isEmpty() ? null : set);
        }
    }

    private static void deliver(Set<Peer> peers, Peer from, byte[] payload, int op) {
        byte[] frame = encodeFrame(payload, op);
        for (Peer p : peers) if (p != from) p.send(frame);
    }

    private static byte[] encodeFrame(byte[] payload, int op) {
        int len = payload.length;
        byte[] head;
        if (len < 126) head = new byte[]{(byte) (0x80 | op), (byte) len};
        else if (len < 65536) head = new byte[]{(byte) (0x80 | op), 126, (byte) (len >> 8), (byte) len};
        else {
            head = new byte[10];
            head[0] = (byte) (0x80 | op); head[1] = 127;
            long l = len;
            for (int i = 9; i >= 2; i--) { head[i] = (byte) l; l >>= 8; }
        }
        byte[] frame = new byte[head.length + len];
        System.arraycopy(head, 0, frame, 0, head.length);
        System.arraycopy(payload, 0, frame, head.length, len);
        return frame;
    }

    // Reads stamp lastHeard, so "heard" means bytes actually arrived — a slow
    // upload keeps its seat, a frozen tab does not. A SocketTimeoutException
    // consumes nothing, so waiting it out leaves the frame stream intact.

    /** First byte of a frame: the one place a timeout is the moment to reap a silent peer. */
    private static int nextFrame(InputStream in, Peer me) throws IOException {
        while (me.alive) {
            try {
                int c = in.read();
                if (c >= 0) me.lastHeard = System.currentTimeMillis();
                return c;
            } catch (SocketTimeoutException e) { if (me.gone()) return -1; }
        }
        return -1;
    }

    private static int mustRead(InputStream in, Peer me) throws IOException {
        while (me.alive) {
            try {
                int c = in.read();
                if (c < 0) throw new IOException("eof");
                me.lastHeard = System.currentTimeMillis();
                return c;
            } catch (SocketTimeoutException e) { if (me.gone()) throw new IOException("silent"); }
        }
        throw new IOException("closed");
    }

    private static void readFully(InputStream in, byte[] buf, Peer me) throws IOException {
        int off = 0;
        while (off < buf.length) {
            if (!me.alive) throw new IOException("closed");
            try {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) throw new IOException("eof");
                off += n;
                me.lastHeard = System.currentTimeMillis();
            } catch (SocketTimeoutException e) { if (me.gone()) throw new IOException("silent"); }
        }
    }
}
