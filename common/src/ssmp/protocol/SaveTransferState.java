package ssmp.protocol;

import java.nio.ByteBuffer;

public final class SaveTransferState {
    public static final byte KIND_DOWNLOAD_REQ = 4;
    public static final byte KIND_DOWNLOAD_META = 5;
    public static final byte KIND_DOWNLOAD_CHUNK_REQ = 6;
    public static final byte KIND_DOWNLOAD_CHUNK = 7;
    public static final byte KIND_QUERY_INFO = 8;

    public static final byte STATUS_OK = 0;
    public static final byte STATUS_NO_SAVE = 1;
    public static final byte STATUS_UP_TO_DATE = 2;
    public static final byte STATUS_ERROR = 3;

    public static final int CHUNK_SIZE = 32768;
    public static final int MAX_SAVE_BYTES = 32 * 1024 * 1024;
    public static final int MAX_CHUNKS = 2048;

    private SaveTransferState() {}

    public static final class SaveSyncMsg {
        public byte kind;
        public byte status;
        public int saveId;
        public int totalBytes;
        public int chunkIndex;
        public int totalChunks;
        public String fingerprint = "";
        public String seedString = "";
        public String hostName = "";
        public String message = "";
        public byte[] data = new byte[0];

        public void encode(ByteBuffer buf) {
            buf.put(kind);
            buf.put(status);
            buf.putInt(saveId);
            buf.putInt(totalBytes);
            buf.putInt(chunkIndex);
            buf.putInt(totalChunks);
            NetProtocol.writeString(buf, fingerprint);
            NetProtocol.writeString(buf, seedString);
            NetProtocol.writeString(buf, hostName);
            NetProtocol.writeString(buf, message);
            if (kind == KIND_DOWNLOAD_CHUNK) {
                int len = data != null ? data.length : 0;
                if (len < 0 || len > CHUNK_SIZE) {
                    throw new IllegalArgumentException("Invalid save chunk size: " + len);
                }
                buf.putInt(len);
                if (len > 0) {
                    buf.put(data, 0, len);
                }
            }
        }

        public static SaveSyncMsg decode(ByteBuffer buf) {
            SaveSyncMsg m = new SaveSyncMsg();
            m.kind = buf.get();
            m.status = buf.get();
            m.saveId = buf.getInt();
            m.totalBytes = buf.getInt();
            m.chunkIndex = buf.getInt();
            m.totalChunks = buf.getInt();
            if (m.totalBytes < 0 || m.totalBytes > MAX_SAVE_BYTES) {
                throw new IllegalArgumentException("Invalid totalBytes: " + m.totalBytes);
            }
            if (m.totalChunks < 0 || m.totalChunks > MAX_CHUNKS) {
                throw new IllegalArgumentException("Invalid totalChunks: " + m.totalChunks);
            }
            m.fingerprint = NetProtocol.readString(buf);
            m.seedString = NetProtocol.readString(buf);
            m.hostName = NetProtocol.readString(buf);
            m.message = NetProtocol.readString(buf);
            if (m.kind == KIND_DOWNLOAD_CHUNK) {
                int len = buf.getInt();
                if (len < 0 || len > CHUNK_SIZE || len > buf.remaining()) {
                    throw new IllegalArgumentException("Invalid save chunk payload length: " + len);
                }
                m.data = new byte[len];
                if (len > 0) {
                    buf.get(m.data);
                }
            }
            return m;
        }
    }
}
