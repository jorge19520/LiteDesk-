package com.litedesk.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.net.InetSocketAddress;
import java.net.Socket;

import hbb.MessageOuterClass;
import hbb.Rendezvous;

/**
 * LiteDesk v0.3 (Phase 4 - Full Interactive Remote Control for Android 4.4.2 / API 19).
 */
public class MainActivity extends Activity {

    private static final String PREFS = "litedesk_prefs";

    private EditText hostInput;
    private EditText passwordInput;
    private CheckBox rememberPwCheck;
    private Spinner qualitySpinner;
    private Spinner codecSpinner;
    private TextView logView;
    private Button testBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#11161D"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("LiteDesk v0.3 (Control Completo)");
        title.setTextColor(Color.parseColor("#4FC3F7"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Cliente ligero RustDesk (H.264/VP8 + Mouse + Teclado) para Android 4.4.2");
        subtitle.setTextColor(Color.parseColor("#B0BEC5"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        subtitle.setPadding(0, dp(4), 0, dp(14));
        root.addView(subtitle);

        // Host input
        root.addView(makeLabel("Host PC (IP:Puerto directo de RustDesk):"));
        hostInput = makeInput(
                prefs.getString("last_host", "192.168.100.39:21118"),
                "Ej. 192.168.100.39:21118",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
        );
        root.addView(hostInput, inputParams());

        // Password input
        root.addView(makeLabel("Contrasena de RustDesk:"));
        boolean savedRemember = prefs.getBoolean("remember_pw", false);
        passwordInput = makeInput(
                savedRemember ? prefs.getString("last_pw", "") : "",
                "Contrasena temporal o fija de RustDesk",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
        );
        root.addView(passwordInput, inputParams());

        rememberPwCheck = new CheckBox(this);
        rememberPwCheck.setText("Recordar contrasena en esta tablet");
        rememberPwCheck.setTextColor(Color.parseColor("#CFD8DC"));
        rememberPwCheck.setChecked(savedRemember);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cbLp.bottomMargin = dp(10);
        root.addView(rememberPwCheck, cbLp);

        // Quality & Codec row
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.bottomMargin = dp(12);

        qualitySpinner = new Spinner(this);
        ArrayAdapter<String> qAdapter = new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Calidad: Balanceada", "Calidad: Baja (rapida)", "Calidad: Alta"}
        );
        qualitySpinner.setAdapter(qAdapter);
        qualitySpinner.setBackgroundColor(Color.parseColor("#1E2732"));

        codecSpinner = new Spinner(this);
        ArrayAdapter<String> cAdapter = new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Codec: H.264 (HW RK3188)", "Codec: VP8", "Codec: Auto"}
        );
        codecSpinner.setAdapter(cAdapter);
        codecSpinner.setBackgroundColor(Color.parseColor("#1E2732"));

        LinearLayout.LayoutParams halfLeft = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        halfLeft.rightMargin = dp(8);
        LinearLayout.LayoutParams halfRight = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        optRow.addView(qualitySpinner, halfLeft);
        optRow.addView(codecSpinner, halfRight);
        root.addView(optRow, rowLp);

        // Primary Connect button
        Button connectBtn = new Button(this);
        connectBtn.setText("CONECTAR Y CONTROLAR PC");
        connectBtn.setBackgroundColor(Color.parseColor("#00897B"));
        connectBtn.setTextColor(Color.WHITE);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        connectBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        LinearLayout.LayoutParams cBtnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
        );
        cBtnLp.bottomMargin = dp(10);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchSession();
            }
        });
        root.addView(connectBtn, cBtnLp);

        // Secondary TCP Probe button
        testBtn = new Button(this);
        testBtn.setText("Probar conexion TCP");
        testBtn.setBackgroundColor(Color.parseColor("#37474F"));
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
        logLp.topMargin = dp(14);
        root.addView(logView, logLp);

        setContentView(scroll);
        runSelfCheck();
    }

    private void launchSession() {
        String raw = hostInput.getText().toString().trim();
        if (raw.isEmpty()) {
            appendLog("ERROR: Escribe la IP de tu PC.");
            return;
        }
        String pw = passwordInput.getText().toString();
        boolean remember = rememberPwCheck.isChecked();
        SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        ed.putString("last_host", raw);
        ed.putBoolean("remember_pw", remember);
        if (remember) {
            ed.putString("last_pw", pw);
        } else {
            ed.remove("last_pw");
        }
        ed.apply();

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

        int qIdx = qualitySpinner.getSelectedItemPosition();
        int qualityVal = qIdx == 1 ? MessageOuterClass.ImageQuality.Low_VALUE
                : qIdx == 2 ? MessageOuterClass.ImageQuality.Best_VALUE
                : MessageOuterClass.ImageQuality.Balanced_VALUE;

        int cIdx = codecSpinner.getSelectedItemPosition();
        int codecVal = cIdx == 1 ? MessageOuterClass.SupportedDecoding.PreferCodec.VP8_VALUE
                : cIdx == 2 ? MessageOuterClass.SupportedDecoding.PreferCodec.Auto_VALUE
                : MessageOuterClass.SupportedDecoding.PreferCodec.H264_VALUE;

        Intent intent = new Intent(this, SessionActivity.class);
        intent.putExtra(SessionActivity.EXTRA_HOST, host);
        intent.putExtra(SessionActivity.EXTRA_PORT, port);
        intent.putExtra(SessionActivity.EXTRA_PASSWORD, pw);
        intent.putExtra(SessionActivity.EXTRA_QUALITY, qualityVal);
        intent.putExtra(SessionActivity.EXTRA_CODEC, codecVal);
        startActivity(intent);
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return tv;
    }

    private EditText makeInput(String text, String hint, int inputType) {
        EditText et = new EditText(this);
        et.setText(text);
        et.setHint(hint);
        et.setInputType(inputType);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#78909C"));
        et.setBackgroundColor(Color.parseColor("#1E2732"));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    private LinearLayout.LayoutParams inputParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(10);
        return lp;
    }

    private void runSelfCheck() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== Controles dentro de la sesion ===\n");
        sb.append(" * Toque corto: clic izquierdo\n");
        sb.append(" * Mantener presionado: clic derecho\n");
        sb.append(" * Arrastrar 1 dedo: arrastrar ventanas / seleccionar\n");
        sb.append(" * 2 dedos: scroll (o toque de 2 dedos = clic derecho)\n");
        sb.append(" * Boton 'Menu' arriba: Teclado, Modo Mouse, Ctrl/Alt/Esc/Win\n\n");
        sb.append("Equipo: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Decodificadores:\n").append(listVideoDecoders());
        logView.setText(sb.toString());
    }

    @SuppressWarnings("deprecation")
    private String listVideoDecoders() {
        StringBuilder sb = new StringBuilder();
        int count = MediaCodecList.getCodecCount();
        for (int i = 0; i < count; i++) {
            MediaCodecInfo info = MediaCodecList.getCodecInfoAt(i);
            if (info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if ("video/avc".equalsIgnoreCase(type)
                        || "video/x-vnd.on2.vp8".equalsIgnoreCase(type)
                        || "video/x-vnd.on2.vp9".equalsIgnoreCase(type)) {
                    sb.append("  * ").append(info.getName()).append(" [").append(type).append("]\n");
                }
            }
        }
        return sb.length() == 0 ? "  (ninguno)\n" : sb.toString();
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
                    appendLog("OK: TCP abierto con " + host + ":" + port + " (" + dt + " ms)");
                } catch (final Exception e) {
                    appendLog("ERROR TCP: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                } finally {
                    if (s != null) {
                        try { s.close(); } catch (Exception ignored) {}
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() { testBtn.setEnabled(true); }
                    });
                }
            }
        }).start();
    }

    private void appendLog(final String line) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() { logView.append("\n" + line); }
        });
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
