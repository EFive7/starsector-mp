package ssmp.client;

import com.fs.starfarer.api.Global;
import org.json.JSONObject;
import ssmp.protocol.FleetRoster;

public final class MpClientConfig {
    public static final String COMMON_PREFS_FILE = "ssmp_client_prefs.json";

    private static volatile String rememberedHost = null;
    private static volatile String rememberedCertificate = "";
    private static volatile int rememberedPort = -1;
    private static volatile String rememberedPlayerName = null;
    private static volatile String rememberedAccessToken = null;
    private static volatile Boolean rememberedAutoHotAlign = null;
    private static volatile MpClientConfig cachedConfig = null;

    public static final class ParsedAddress {
        public final String host;
        public final int port;
        public final String certificate;
        public final String error;

        ParsedAddress(String host, int port, String certificate, String error) {
            this.host = host;
            this.port = port;
            this.certificate = certificate;
            this.error = error;
        }
    }

    public String serverHost = "127.0.0.1";
    public int serverPort = FleetRoster.DEFAULT_PORT;
    public String serverCertificateSha256 = "";
    public String playerName = "Pilot";
    public String accessToken = "";
    public boolean autoHotAlign = true;

    private MpClientConfig copy() {
        MpClientConfig c = new MpClientConfig();
        c.serverHost = this.serverHost;
        c.serverPort = this.serverPort;
        c.serverCertificateSha256 = this.serverCertificateSha256;
        c.playerName = this.playerName;
        c.accessToken = this.accessToken;
        c.autoHotAlign = this.autoHotAlign;
        return c;
    }

    public static void invalidateCache() {
        cachedConfig = null;
    }

    public static void rememberAccessToken(String token) {
        rememberedAccessToken = normalizeAccessToken(token);
        cachedConfig = null;
    }

    public static void rememberAutoHotAlign(boolean enabled) {
        rememberedAutoHotAlign = enabled;
        cachedConfig = null;
    }

    public static boolean saveAutoHotAlign(boolean enabled) {
        MpClientConfig cur = load();
        return savePreferences(
                cur.playerName,
                cur.serverHost,
                cur.serverPort,
                cur.serverCertificateSha256,
                cur.accessToken,
                enabled
        );
    }

    public static String normalizeAccessToken(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c) && c != '\r' && c != '\n') {
                sb.append(c);
            }
        }
        String trimmed = sb.toString().trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    public static void remember(String playerName, String host, int port) {
        String keepCert = rememberedCertificate != null ? rememberedCertificate : "";
        remember(playerName, host, port, keepCert);
    }

    public static void remember(String playerName, String host, int port, String certificate) {
        rememberedCertificate = normalizeCertificate(certificate);
        rememberedPlayerName = playerName;
        rememberedHost = host;
        rememberedPort = port;
        cachedConfig = null;
    }

    public static String normalizeCertificate(String raw) {
        if (raw == null) return "";
        return raw.replace(":", "").replaceAll("\\s+", "").trim().toLowerCase();
    }

    public static boolean isValidSha256OrEmpty(String raw) {
        String norm = normalizeCertificate(raw);
        if (norm.isEmpty()) return true;
        if (norm.length() != 64) return false;
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    public static ParsedAddress parseAddressInput(String rawHost, String rawPort, String rawCert) {
        String hostIn = rawHost != null ? rawHost.trim().replace('\uFF1A', ':').replace('\uFF03', '#') : "";
        int schemeIdx = hostIn.indexOf("://");
        if (schemeIdx >= 0) {
            hostIn = hostIn.substring(schemeIdx + 3).trim();
        }
        String portIn = rawPort != null ? rawPort.trim() : "";
        String certOut = normalizeCertificate(rawCert);
        int hash = hostIn.indexOf('#');
        if (hash >= 0) {
            String pin = normalizeCertificate(hostIn.substring(hash + 1));
            if (!pin.isEmpty()) certOut = pin;
            hostIn = hostIn.substring(0, hash).trim();
        }
        int slash = hostIn.indexOf('/');
        if (slash >= 0) hostIn = hostIn.substring(0, slash).trim();

        String hostOut = hostIn;
        String portStr = portIn;
        if (hostOut.startsWith("[")) {
            int close = hostOut.indexOf(']');
            if (close < 0) return new ParsedAddress("", 0, "", "IPv6 地址缺少 ]");
            String rest = hostOut.substring(close + 1).trim();
            hostOut = hostOut.substring(1, close).trim();
            if (rest.startsWith(":")) portStr = rest.substring(1).trim();
            else if (!rest.isEmpty()) return new ParsedAddress("", 0, "", "服务器地址格式无效");
        } else {
            int firstColon = hostOut.indexOf(':');
            int lastColon = hostOut.lastIndexOf(':');
            if (firstColon >= 0 && firstColon == lastColon) {
                portStr = hostOut.substring(firstColon + 1).trim();
                hostOut = hostOut.substring(0, firstColon).trim();
            }
        }
        if (hostOut.isEmpty()) return new ParsedAddress("", 0, "", "服务器地址不能为空");
        for (int i = 0; i < hostOut.length(); i++) {
            char c = hostOut.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || c == '.' || c == '-' || c == '_' || c == ':' || c == '%';
            if (!ok) return new ParsedAddress("", 0, "", "服务器地址含非法字符");
        }
        if (portStr.isEmpty()) portStr = "25565";
        int portNum;
        try {
            portNum = Integer.parseInt(portStr);
        } catch (NumberFormatException ex) {
            return new ParsedAddress("", 0, "", "端口必须为 1~65535 的数字");
        }
        if (portNum < 1 || portNum > 65535) {
            return new ParsedAddress("", 0, "", "端口范围必须为 1~65535");
        }
        if (!isValidSha256OrEmpty(certOut)) {
            return new ParsedAddress("", 0, "", "TLS 指纹需为 64 位十六进制字符或留空");
        }
        return new ParsedAddress(hostOut, portNum, certOut, null);
    }

    public static boolean savePreferences(String playerName, String host, int port, String certificate, String accessToken) {
        boolean existingAlign = load().autoHotAlign;
        return savePreferences(playerName, host, port, certificate, accessToken, existingAlign);
    }

    public static boolean savePreferences(String playerName, String host, int port, String certificate, String accessToken, boolean autoHotAlign) {
        String safeName = (playerName != null && !playerName.trim().isEmpty()) ? playerName.trim() : "Pilot";
        if (safeName.length() > 24) safeName = safeName.substring(0, 24);
        String safeHost = (host != null && !host.trim().isEmpty()) ? host.trim() : "127.0.0.1";
        int safePort = (port >= 1 && port <= 65535) ? port : FleetRoster.DEFAULT_PORT;
        String safeCert = normalizeCertificate(certificate);
        String safeToken = normalizeAccessToken(accessToken);
        remember(safeName, safeHost, safePort, safeCert);
        rememberAccessToken(safeToken);
        rememberAutoHotAlign(autoHotAlign);

        String json = "{\n"
                + "  \"serverHost\": \"" + escapeJson(safeHost) + "\",\n"
                + "  \"serverPort\": " + safePort + ",\n"
                + "  \"serverCertificateSha256\": \"" + escapeJson(safeCert) + "\",\n"
                + "  \"playerName\": \"" + escapeJson(safeName) + "\",\n"
                + "  \"accessToken\": \"" + escapeJson(safeToken) + "\",\n"
                + "  \"autoHotAlign\": " + autoHotAlign + ",\n"
                + "  \"updatedAtMs\": " + System.currentTimeMillis() + "\n"
                + "}\n";
        try {
            if (Global.getSettings() == null) return false;
            Global.getSettings().writeTextFileToCommon(COMMON_PREFS_FILE, json);
            cachedConfig = null;
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    private static String escapeJson(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static void applyJsonObject(MpClientConfig cfg, JSONObject json) {
        if (json == null) return;
        String host = json.optString("serverHost", "").trim();
        if (!host.isEmpty()) cfg.serverHost = host;
        if (json.has("serverCertificateSha256")) {
            cfg.serverCertificateSha256 = normalizeCertificate(json.optString("serverCertificateSha256", ""));
        }
        int port = json.optInt("serverPort", -1);
        if (port >= 1 && port <= 65535) cfg.serverPort = port;
        String name = json.optString("playerName", "").trim();
        if (!name.isEmpty()) cfg.playerName = name;
        if (json.has("accessToken")) {
            cfg.accessToken = normalizeAccessToken(json.optString("accessToken", ""));
        }
        if (json.has("autoHotAlign")) {
            cfg.autoHotAlign = json.optBoolean("autoHotAlign", cfg.autoHotAlign);
        }
    }

    public static MpClientConfig load() {
        MpClientConfig cached = cachedConfig;
        if (cached != null) {
            return cached.copy();
        }
        MpClientConfig cfg = new MpClientConfig();
        try {
            if (Global.getSettings() != null) {
                JSONObject json = Global.getSettings().loadJSON("data/config/ss_mp_client.json");
                applyJsonObject(cfg, json);
            }
        } catch (Exception e) {
            if (Global.getSettings() != null) {
                Global.getLogger(MpClientConfig.class).warn("Failed to load ss_mp_client.json, using defaults", e);
            }
        }
        try {
            if (Global.getSettings() != null && Global.getSettings().fileExistsInCommon(COMMON_PREFS_FILE)) {
                String raw = Global.getSettings().readTextFileFromCommon(COMMON_PREFS_FILE);
                if (raw != null && !raw.trim().isEmpty()) {
                    applyJsonObject(cfg, new JSONObject(raw));
                }
            }
        } catch (Exception e) {
            if (Global.getSettings() != null) {
                Global.getLogger(MpClientConfig.class).warn("Failed to load common ssmp_client_prefs.json", e);
            }
        }
        if (rememberedHost != null && !rememberedHost.isEmpty()) {
            cfg.serverHost = rememberedHost;
            cfg.serverCertificateSha256 = rememberedCertificate;
        }
        if (rememberedPort > 0) cfg.serverPort = rememberedPort;
        if (rememberedPlayerName != null && !rememberedPlayerName.isEmpty()) cfg.playerName = rememberedPlayerName;
        if (rememberedAccessToken != null) cfg.accessToken = rememberedAccessToken;
        if (rememberedAutoHotAlign != null) cfg.autoHotAlign = rememberedAutoHotAlign;
        if (Global.getSettings() != null) {
            cachedConfig = cfg.copy();
        }
        return cfg;
    }
}
