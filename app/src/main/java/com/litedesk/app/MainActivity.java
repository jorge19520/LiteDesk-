package com.litedesk.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.InetSocketAddress;
import java.net.Socket;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * LiteDesk Phase 1 Shell Activity (Android 4.4.2 / API 19 compatible).
 * Verifies Protobuf protocol generation, hardware MediaCodec decoders,
 * and direct TCP connectivity to a RustDesk host (default port 21118).
 */
public class MainActivity extends Activity {

    private EditText hostInput;
    private TextView logView;
    private Button testBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#11161D"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("LiteDesk v0.1 (Fase 1)");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Cliente ligero compatible con RustDesk para Android 4.4.2 (API 19)");
        subtitle.setTextColor(Color.parseColor("#B0BEC5"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        TextView hostLabel = new TextView(this);
        hostLabel.setText("Host PC (IP:Puerto directo de RustDesk):");
        hostLabel.setTextColor(Color.WHITE);
        hostLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        root.addView(hostLabel);

        hostInput = new EditText(this);
        hostInput.setText("192.168.100.39:21118");
        hostInput.setHint("Ej. 192.168.100.39:21118");
        hostInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        hostInput.setTextColor(Color.WHITE);
        hostInput.setHintTextColor(Color.parseColor("#78909C"));
        hostInput.setBackgroundColor(Color.parseColor("#1E2732"));
        hostInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        inputLp.topMargin = dp(6);
        inputLp.bottomMargin = dp(12);
        root.addView(hostInput, inputLp);

        testBtn = new Button(this);
        testBtn.setText("Probar conexion TCP a RustDesk");
        testBtn.setBackgroundColor(Color.parseColor("#0288D1"));
        testBtn.setTextColor(Color.WHITE);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runTcpProbe();
            }
        });
        root.addView(testBtn);

        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#CFD8DC"));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        logView.setBackgroundColor(Color.parseColor("#0B0F14"));
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        logLp.topMargin = dp(16);
        root.addView(logView, logLp);

        setContentView(scroll);

        runSelfCheck();
    }

    private void runSelfCheck() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Diagnostico LiteDesk Fase 1 ===\n");
        sb.append("Dispositivo: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");

        try {
            MessageOuterClass.Message msg = MessageOuterClass.Message.newBuilder()
                    .setTestDelay(MessageOuterClass.TestDelay.newBuilder().setTime(12345L).build())
                    .build();
            byte[] encoded = msg.toByteArray();
            MessageOuterClass.Message decoded = MessageOuterClass.Message.parseFrom(encoded);
            Rendezvous.RendezvousMessage rmsg = Rendezvous.RendezvousMessage.newBuilder()
                    .setTestNatRequest(Rendezvous.TestNatRequest.newBuilder().setSerial(1).build())
                    .build();
            sb.append("Protobuf OK: Message(").append(decoded.getTestDelay().getTime())
                    .append("), Rendezvous(").append(rmsg.toByteArray().length).append(" B)\n");
        } catch (Throwable t) {
            sb.append("Protobuf ERROR: ").append(t.getMessage()).append("\n");
        }

        sb.append("\nDecodificadores MediaCodec (H.264 / VP8 / VP9):\n");
        sb.append(listVideoDecoders());
        logView.setText(sb.toString());
    }

    @SuppressWarnings("deprecation")
    private String listVideoDecoders() {
        StringBuilder sb = new StringBuilder();
        int count = MediaCodecList.getCodecCount();
        for (int i = 0; i < count; i++) {
            MediaCodecInfo info = MediaCodecList.getCodecInfoAt(i);
            if (info.isEncoder()) {
                continue;
            }
            for (String type : info.getSupportedTypes()) {
                if ("video/avc".equalsIgnoreCase(type)
                        || "video/x-vnd.on2.vp8".equalsIgnoreCase(type)
                        || "video/x-vnd.on2.vp9".equalsIgnoreCase(type)) {
                    sb.append("  * ").append(info.getName()).append(" [").append(type).append("]\n");
                }
            }
        }
        return sb.length() == 0 ? "  (ninguno detectado)\n" : sb.toString();
    }

    private void runTcpProbe() {
        final String raw = hostInput.getText().toString().trim();
        testBtn.setEnabled(false);
        appendLog("\n-> Probando TCP hacia " + raw + " ...");

        new Thread(new Runnable() {
            @Override
            public void run() {
                String host = raw;
                int port = 21118;
                int colon = raw.lastIndexOf(':');
                if (colon > 0 && colon < raw.length() - 1) {
                    host = raw.substring(0, colon);
                    try {
                        port = Integer.parseInt(raw.substring(colon + 1));
                    } catch (NumberFormatException ignored) {
                    }
                }
                long t0 = System.currentTimeMillis();
                Socket s = null;
                try {
                    s = new Socket();
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress(host, port), 5000);
                    final long dt = System.currentTimeMillis() - t0;
                    appendLog("OK: Conexion TCP abierta con " + host + ":" + port + " (" + dt + " ms)");
                } catch (final Exception e) {
                    appendLog("ERROR TCP: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                } finally {
                    if (s != null) {
                        try {
                            s.close();
                        } catch (Exception ignored) {
                        }
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            testBtn.setEnabled(true);
                        }
                    });
                }
            }
        }).start();
    }

    private void appendLog(final String line) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                logView.append("\n" + line);
            }
        });
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
