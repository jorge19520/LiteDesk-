package com.litedesk.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Pure-Java persistent store for saved LiteDesk remote sessions and their passwords.
 * Avoids android.jar org.json stubs so serialization is 100% unit-testable on the JVM.
 */
public final class SavedSessionStore {

    private static final String PREFS_NAME = "litedesk_prefs";
    private static final String KEY_SESSIONS = "saved_sessions_v1";
    private static final int MAX_SESSIONS = 15;

    public static final class SavedSession {
        public String target;
        public String label;
        public String password;
        public int qualityVal;
        public int codecVal;
        public boolean audio;
        public String idServer;
        public String relayServer;
        public String serverKey;
        public long lastConnectedMs;

        public SavedSession(
                String target,
                String label,
                String password,
                int qualityVal,
                int codecVal,
                boolean audio,
                String idServer,
                String relayServer,
                String serverKey,
                long lastConnectedMs
        ) {
            this.target = safe(target).trim();
            this.label = safe(label).trim();
            this.password = safe(password);
            this.qualityVal = qualityVal;
            this.codecVal = codecVal;
            this.audio = audio;
            this.idServer = safe(idServer).trim();
            this.relayServer = safe(relayServer).trim();
            this.serverKey = safe(serverKey).trim();
            this.lastConnectedMs = lastConnectedMs;
        }
    }

    private SavedSessionStore() {
    }

    public static List<SavedSession> load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return deserialize(prefs.getString(KEY_SESSIONS, ""));
    }

    public static void saveOrUpdate(Context context, SavedSession entry) {
        if (entry == null || entry.target.isEmpty()) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<SavedSession> list = deserialize(prefs.getString(KEY_SESSIONS, ""));
        List<SavedSession> updated = upsertList(list, entry, MAX_SESSIONS);
        prefs.edit().putString(KEY_SESSIONS, serialize(updated)).apply();
    }

    public static void updateLabel(Context context, String target, String peerLabel) {
        if (target == null || target.trim().isEmpty() || peerLabel == null || peerLabel.trim().isEmpty()) {
            return;
        }
        String normTarget = normalizeKey(target);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<SavedSession> list = deserialize(prefs.getString(KEY_SESSIONS, ""));
        boolean changed = false;
        for (SavedSession s : list) {
            if (normalizeKey(s.target).equals(normTarget)) {
                if (!peerLabel.trim().equals(s.label)) {
                    s.label = peerLabel.trim();
                    changed = true;
                }
            }
        }
        if (changed) {
            prefs.edit().putString(KEY_SESSIONS, serialize(list)).apply();
        }
    }

    public static void delete(Context context, String target) {
        if (target == null) return;
        String normTarget = normalizeKey(target);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<SavedSession> list = deserialize(prefs.getString(KEY_SESSIONS, ""));
        List<SavedSession> remaining = new ArrayList<SavedSession>();
        for (SavedSession s : list) {
            if (!normalizeKey(s.target).equals(normTarget)) {
                remaining.add(s);
            }
        }
        prefs.edit().putString(KEY_SESSIONS, serialize(remaining)).apply();
    }

    public static List<SavedSession> upsertList(List<SavedSession> existing, SavedSession entry, int maxItems) {
        List<SavedSession> out = new ArrayList<SavedSession>();
        String key = normalizeKey(entry.target);
        String keptLabel = entry.label;
        for (SavedSession s : existing) {
            if (normalizeKey(s.target).equals(key)) {
                if ((keptLabel == null || keptLabel.isEmpty()) && s.label != null && !s.label.isEmpty()) {
                    keptLabel = s.label;
                }
            } else {
                out.add(s);
            }
        }
        SavedSession merged = new SavedSession(
                entry.target,
                keptLabel,
                entry.password,
                entry.qualityVal,
                entry.codecVal,
                entry.audio,
                entry.idServer,
                entry.relayServer,
                entry.serverKey,
                entry.lastConnectedMs
        );
        out.add(0, merged);
        Collections.sort(out, new Comparator<SavedSession>() {
            @Override
            public int compare(SavedSession a, SavedSession b) {
                if (a.lastConnectedMs == b.lastConnectedMs) return 0;
                return b.lastConnectedMs > a.lastConnectedMs ? 1 : -1;
            }
        });
        if (out.size() > maxItems) {
            return new ArrayList<SavedSession>(out.subList(0, maxItems));
        }
        return out;
    }

    public static String normalizeKey(String target) {
        if (target == null) return "";
        String t = target.trim();
        if (!t.contains(".") && !t.contains(":")) {
            return t.replaceAll("\\s+", "");
        }
        return t.toLowerCase();
    }

    public static String serialize(List<SavedSession> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (SavedSession s : list) {
            if (s == null || s.target.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(enc(s.target)).append('|')
                    .append(enc(s.label)).append('|')
                    .append(enc(s.password)).append('|')
                    .append(s.qualityVal).append('|')
                    .append(s.codecVal).append('|')
                    .append(s.audio ? '1' : '0').append('|')
                    .append(enc(s.idServer)).append('|')
                    .append(enc(s.relayServer)).append('|')
                    .append(enc(s.serverKey)).append('|')
                    .append(s.lastConnectedMs);
        }
        return sb.toString();
    }

    public static List<SavedSession> deserialize(String raw) {
        List<SavedSession> list = new ArrayList<SavedSession>();
        if (raw == null || raw.trim().isEmpty()) return list;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", -1);
            if (p.length < 10) continue;
            try {
                String target = dec(p[0]);
                if (target.isEmpty()) continue;
                String label = dec(p[1]);
                String pw = dec(p[2]);
                int q = Integer.parseInt(p[3]);
                int c = Integer.parseInt(p[4]);
                boolean aud = "1".equals(p[5]);
                String idS = dec(p[6]);
                String relS = dec(p[7]);
                String keyS = dec(p[8]);
                long ts = Long.parseLong(p[9]);
                list.add(new SavedSession(target, label, pw, q, c, aud, idS, relS, keyS, ts));
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String enc(String text) {
        if (text == null || text.isEmpty()) return "";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String dec(String hex) {
        if (hex == null || hex.isEmpty() || (hex.length() % 2) != 0) return "";
        int n = hex.length() / 2;
        byte[] bytes = new byte[n];
        for (int i = 0; i < n; i++) {
            int hi = Character.digit(hex.charAt(2 * i), 16);
            int lo = Character.digit(hex.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return "";
            bytes[i] = (byte) ((hi << 4) | lo);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
