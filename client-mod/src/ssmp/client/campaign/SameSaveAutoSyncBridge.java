package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import org.json.JSONObject;

final class SameSaveAutoSyncBridge {
    static final String FRIEND_REQ_FILE = "ssmp_friend_req.json";
    static final String STATUS_FILE = "ssmp_sync_status.json";
    static final String AUTOJOIN_FILE = "ssmp_autojoin_pending.json";

    static final class SyncStatus {
        String role = "";
        String state = "";
        long requestId;
        int totalBytes;
        String fingerprint = "";
        String seedString = "";
        String hostName = "";
        String message = "";
        long updatedAtMs;
        long heartbeatAtMs;
    }

    private SameSaveAutoSyncBridge() {}

    static long writeFriendDownloadRequest() {
        return writeFriendDownloadRequest(false);
    }

    static long writeFriendDownloadRequest(boolean force) {
        long now = System.currentTimeMillis();
        SyncStatus prev = readStatus();
        long reqId = prev != null ? Math.max(now, prev.requestId + 1L) : now;
        String json = "{\n"
                + "  \"action\": \"download\",\n"
                + "  \"force\": " + force + ",\n"
                + "  \"requestId\": " + reqId + ",\n"
                + "  \"requestedAtMs\": " + now + "\n"
                + "}\n";
        try {
            Global.getSettings().writeTextFileToCommon(FRIEND_REQ_FILE, json);
            return reqId;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    static SyncStatus readStatus() {
        try {
            if (Global.getSettings() == null || !Global.getSettings().fileExistsInCommon(STATUS_FILE)) return null;
            String raw = Global.getSettings().readTextFileFromCommon(STATUS_FILE);
            if (raw == null || raw.trim().isEmpty()) return null;
            JSONObject obj = new JSONObject(raw);
            SyncStatus st = new SyncStatus();
            st.role = obj.optString("role", "");
            st.state = obj.optString("state", "");
            st.requestId = obj.optLong("requestId", 0L);
            st.totalBytes = obj.optInt("totalBytes", 0);
            st.fingerprint = obj.optString("fingerprint", "");
            st.seedString = obj.optString("seedString", "");
            st.hostName = obj.optString("hostName", "");
            st.message = obj.optString("message", "");
            st.updatedAtMs = obj.optLong("updatedAtMs", 0L);
            st.heartbeatAtMs = obj.optLong("heartbeatAtMs", 0L);
            return st;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isDaemonAlive(String expectedRole) {
        SyncStatus st = readStatus();
        if (st == null || Math.abs(System.currentTimeMillis() - st.heartbeatAtMs) > 20_000L) return false;
        return expectedRole == null
                || expectedRole.equals(st.role)
                || "auto".equals(st.role)
                || "friend".equals(st.role);
    }

    static void armAutoJoinAfterLoad(String seedString) {
        long expires = System.currentTimeMillis() + 180_000L;
        String json = "{\n"
                + "  \"seedString\": \"" + escapeJson(seedString != null ? seedString : "") + "\",\n"
                + "  \"expiresAtMs\": " + expires + "\n"
                + "}\n";
        try {
            Global.getSettings().writeTextFileToCommon(AUTOJOIN_FILE, json);
        } catch (Throwable ignored) {
        }
    }

    static boolean consumeMatchingAutoJoin(String currentSeed) {
        try {
            if (Global.getSettings() == null || !Global.getSettings().fileExistsInCommon(AUTOJOIN_FILE)) return false;
            String raw = Global.getSettings().readTextFileFromCommon(AUTOJOIN_FILE);
            Global.getSettings().deleteTextFileFromCommon(AUTOJOIN_FILE);
            if (raw == null || raw.trim().isEmpty()) return false;
            JSONObject obj = new JSONObject(raw);
            long expires = obj.optLong("expiresAtMs", 0L);
            if (System.currentTimeMillis() > expires) return false;
            String seed = obj.optString("seedString", "");
            return seed.isEmpty() || seed.equals(currentSeed);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
