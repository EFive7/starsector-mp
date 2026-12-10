package ssmp.protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.ArrayDeque;

public final class TcpFrameQueue {
    private static final int MAX_PENDING_BYTES = 6 * 1024 * 1024;
    private static final int MAX_FRAMES = 512;
    private final ArrayDeque<ByteBuffer> frames = new ArrayDeque<>();
    private int pendingBytes;

    public void add(ByteBuffer payload) throws IOException {
        int len = payload.remaining();
        if (len == 0 || len > NetProtocol.MAX_PACKET_SIZE || frames.size() >= MAX_FRAMES
                || pendingBytes + len + 2 > MAX_PENDING_BYTES) {
            throw new IOException("TCP send queue limit");
        }
        ByteBuffer frame = ByteBuffer.allocate(len + 2);
        frame.putShort((short) len).put(payload).flip();
        frames.addLast(frame);
        pendingBytes += frame.remaining();
    }

    public void flush(WritableByteChannel channel) throws IOException {
        while (!frames.isEmpty()) {
            ByteBuffer head = frames.getFirst();
            pendingBytes -= channel.write(head);
            if (head.hasRemaining()) return;
            frames.removeFirst();
        }
    }

    public boolean isEmpty() {
        return frames.isEmpty();
    }

    public void clear() {
        frames.clear();
        pendingBytes = 0;
    }

    public int pendingFrames() {
        return frames.size();
    }

    public int pendingBytes() {
        return pendingBytes;
    }
}
