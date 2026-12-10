package ssmp.protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.SocketChannel;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;

public final class TlsChannel implements ByteChannel {
    private static final ByteBuffer EMPTY = ByteBuffer.allocate(0);
    private final SocketChannel socket;
    private final SSLEngine engine;
    private final ByteBuffer incoming;
    private final ByteBuffer outgoing;
    private final ByteBuffer clear;
    private boolean eof;
    private java.util.concurrent.CompletableFuture<Void> delegated;

    public TlsChannel(SocketChannel socket, SSLEngine engine) throws IOException {
        this.socket = socket;
        this.engine = engine;
        int packet = engine.getSession().getPacketBufferSize();
        incoming = ByteBuffer.allocate(packet * 2);
        outgoing = ByteBuffer.allocate(packet * 2);
        outgoing.flip();
        clear = ByteBuffer.allocate(engine.getSession().getApplicationBufferSize() * 2);
        engine.beginHandshake();
    }

    public void acceptPrefix(ByteBuffer prefix) throws IOException {
        if (prefix.remaining() > incoming.remaining()) throw new IOException("Oversized TLS prefix");
        incoming.put(prefix);
    }

    public boolean wantsWrite() {
        return outgoing.hasRemaining() || (delegated == null && engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_WRAP);
    }

    public boolean readyToWrite() {
        return delegated == null && !outgoing.hasRemaining() && engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING;
    }

    private void flush() throws IOException {
        if (outgoing.hasRemaining()) socket.write(outgoing);
    }

    private SSLEngineResult wrap(ByteBuffer source) throws IOException {
        outgoing.clear();
        SSLEngineResult result = engine.wrap(source, outgoing);
        outgoing.flip();
        if (result.getStatus() != SSLEngineResult.Status.OK) throw new IOException("TLS write: " + result.getStatus());
        flush();
        return result;
    }

    private boolean unwrap(boolean internal) throws IOException {
        if (!internal && incoming.position() == 0 && !receive()) return false;
        for (;;) {
            incoming.flip();
            SSLEngineResult result = engine.unwrap(incoming, clear);
            incoming.compact();
            switch (result.getStatus()) {
                case CLOSED -> { eof = true; return false; }
                case BUFFER_OVERFLOW -> { return false; }
                case BUFFER_UNDERFLOW -> { if (!receive()) return false; }
                case OK -> { return result.bytesConsumed() > 0 || result.bytesProduced() > 0
                        || result.getHandshakeStatus() != SSLEngineResult.HandshakeStatus.NEED_UNWRAP; }
            }
        }
    }

    private boolean receive() throws IOException {
        if (!incoming.hasRemaining()) throw new IOException("Oversized TLS record");
        int count = socket.read(incoming);
        if (count < 0) eof = true;
        return count > 0;
    }

    public boolean pump() throws IOException {
        if (delegated != null) {
            if (!delegated.isDone()) return false;
            try { delegated.join(); } catch (java.util.concurrent.CompletionException ex) { throw new IOException("TLS handshake failed", ex); }
            delegated = null;
        }
        flush();
        while (!outgoing.hasRemaining() && !eof) {
            switch (engine.getHandshakeStatus()) {
                case NEED_TASK -> {
                    Runnable task = engine.getDelegatedTask();
                    if (task != null && !engine.getUseClientMode()) {
                        delegated = java.util.concurrent.CompletableFuture.runAsync(task);
                        return false;
                    }
                    if (task != null) task.run();
                }
                case NEED_WRAP -> wrap(EMPTY);
                case NEED_UNWRAP -> { if (!unwrap(false)) return false; }
                case NEED_UNWRAP_AGAIN -> { if (!unwrap(true)) return false; }
                default -> { return true; }
            }
        }
        return !eof && engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING;
    }

    @Override public int read(ByteBuffer target) throws IOException {
        if (clear.position() == 0 && pump()) unwrap(false);
        clear.flip();
        int count = Math.min(target.remaining(), clear.remaining());
        int limit = clear.limit();
        clear.limit(clear.position() + count);
        target.put(clear);
        clear.limit(limit);
        clear.compact();
        return count > 0 ? count : eof ? -1 : 0;
    }

    public boolean bufferedInput() { return clear.position() > 0 || incoming.position() >= 5
            && incoming.position() >= 5 + (incoming.getShort(3) & 0xffff); }

    @Override public int write(ByteBuffer source) throws IOException {
        if (!pump() || outgoing.hasRemaining()) return 0;
        return wrap(source).bytesConsumed();
    }
    @Override public boolean isOpen() { return socket.isOpen() && !eof; }
    @Override public void close() throws IOException { socket.close(); }
}
