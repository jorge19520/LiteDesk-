package com.litedesk.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.litedesk.app.data.SavedSessionStore;
import com.litedesk.app.data.SavedSessionStore.SavedSession;
import com.litedesk.app.protocol.RendezvousClient;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;

import hbb.MessageOuterClass;

/**
 * LiteDesk v0.6 (Purple Theme + Saved Sessions w/ Passwords + No Auto-Keyboard):
 * Supports both LAN Direct IP (IP:21118) and global 9-digit RustDesk IDs via Rendezvous/Relay.
 */
public class MainActivity extends Activity {

    private static final String PREFS = "litedesk_prefs";

    private static final String COL_BG = "#100B1C";
    private static final String COL_CARD = "#1B132E";
    private static final String COL_INPUT = "#251A3E";
    private static final String COL_PRIMARY = "#7B1FA2";
    private static final String COL_PRIMARY_BRIGHT = "#8E24AA";
    private static final String COL_SECONDARY = "#312252";
    private static final String COL_LOG_BG = "#0A0712";

    private LinearLayout root;
    private EditText aliasInput;
    private EditText targetInput;
    private EditText passwordInput;
    private CheckBox rememberPwCheck;
    private CheckBox enableAudioCheck;
    private Spinner qualitySpinner;
    private Spinner codecSpinner;
    private LinearLayout serverBox;
    private EditText idServerInput;
    private EditText relayServerInput;
    private EditText serverKeyInput;
    private LinearLayout sessionsSection;
    private LinearLayout sessionsListContainer;
    private TextView logView;
    private Button testBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        );

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor(COL_BG));
        scroll.setDescendantFocusability(ScrollView.FOCUS_BEFORE_DESCENDANTS);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("LiteDesk v1.0");
        title.setTextColor(Color.parseColor("#CE93D8"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Cliente ligero RustDesk: Sesiones con alias + Zoom 4 dedos + Audio + Puntero");
        subtitle.setTextColor(Color.parseColor("#C5B3DF"));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setPadding(0, dp(3), 0, dp(12));
        root.addView(subtitle);

        // Saved sessions section (shown when user has previous connections)
        sessionsSection = new LinearLayout(this);
        sessionsSection.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ssLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        ssLp.bottomMargin = dp(12);

        TextView sessionsTitle = new TextView(this);
        sessionsTitle.setText("Sesiones guardadas (toca para cargar o conectar):");
        sessionsTitle.setTextColor(Color.parseColor("#E1BEE7"));
        sessionsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sessionsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        sessionsTitle.setPadding(0, 0, 0, dp(6));
        sessionsSection.addView(sessionsTitle);

        sessionsListContainer = new LinearLayout(this);
        sessionsListContainer.setOrientation(LinearLayout.VERTICAL);
        sessionsSection.addView(sessionsListContainer);
        root.addView(sessionsSection, ssLp);

        // Custom display label (optional, does not alter credentials)
        root.addView(makeLabel("Nombre para identificar esta sesion (opcional):"));
        aliasInput = makeInput(
                prefs.getString("last_alias", ""),
                "Ej. PC Oficina, Lap Casa (solo visual)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
        );
        root.addView(aliasInput, inputParams());

        // Target input (IP:port OR RustDesk ID) - never pre-populated with any private host
        root.addView(makeLabel("IP del PC (red local) o ID de RustDesk (9 digitos):"));
        targetInput = makeInput(
                prefs.getString("last_host", ""),
                "Ej. 192.168.1.50:21118  o  123 456 789",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
        );
        root.addView(targetInput, inputParams());

        // Password input
        root.addView(makeLabel("Contrasena de RustDesk:"));
        boolean savedRemember = prefs.getBoolean("remember_pw", true);
        passwordInput = makeInput(
                savedRemember ? prefs.getString("last_pw", "") : "",
                "Contrasena temporal o fija de RustDesk",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
        );
        root.addView(passwordInput, inputParams());

        // Checkboxes row
        LinearLayout checkRow = new LinearLayout(this);
        checkRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        crLp.bottomMargin = dp(10);

        enableAudioCheck = new CheckBox(this);
        enableAudioCheck.setText("Audio del PC");
        enableAudioCheck.setTextColor(Color.parseColor("#CE93D8"));
        enableAudioCheck.setChecked(prefs.getBoolean("enable_audio", true));

        rememberPwCheck = new CheckBox(this);
        rememberPwCheck.setText("Guardar contrasena");
        rememberPwCheck.setTextColor(Color.parseColor("#E1BEE7"));
        rememberPwCheck.setChecked(savedRemember);

        LinearLayout.LayoutParams halfCb = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        checkRow.addView(enableAudioCheck, halfCb);
        checkRow.addView(rememberPwCheck, halfCb);
        root.addView(checkRow, crLp);

        // Quality & Codec row
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.bottomMargin = dp(12);

        qualitySpinner = new Spinner(this);
        qualitySpinner.setAdapter(new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Calidad: Balanceada", "Calidad: Baja (rapida)", "Calidad: Alta"}
        ));
        qualitySpinner.setBackgroundColor(Color.parseColor(COL_INPUT));

        codecSpinner = new Spinner(this);
        codecSpinner.setAdapter(new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Codec: H.264 (HW RK3188)", "Codec: VP8", "Codec: Auto"}
        ));
        codecSpinner.setBackgroundColor(Color.parseColor(COL_INPUT));

        LinearLayout.LayoutParams halfLeft = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        halfLeft.rightMargin = dp(8);
        LinearLayout.LayoutParams halfRight = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        optRow.addView(qualitySpinner, halfLeft);
        optRow.addView(codecSpinner, halfRight);
        root.addView(optRow, rowLp);

        // Primary Connect button
        Button connectBtn = new Button(this);
        connectBtn.setText("CONECTAR Y CONTROLAR PC");
        connectBtn.setBackgroundColor(Color.parseColor(COL_PRIMARY));
        connectBtn.setTextColor(Color.WHITE);
        connectBtn.setTypeface(Typeface.DEFAULT_BOLD);
        connectBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        LinearLayout.LayoutParams cBtnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50)
        );
        cBtnLp.bottomMargin = dp(10);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchSession();
            }
        });
        root.addView(connectBtn, cBtnLp);

        // Secondary buttons row: Custom Server config + TCP Probe
        LinearLayout secRow = new LinearLayout(this);
        secRow.setOrientation(LinearLayout.HORIZONTAL);

        final Button serverToggleBtn = new Button(this);
        serverToggleBtn.setText("Servidor ID/Relay (Opcional)");
        serverToggleBtn.setBackgroundColor(Color.parseColor(COL_SECONDARY));
        serverToggleBtn.setTextColor(Color.parseColor("#E1BEE7"));
        serverToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = serverBox.getVisibility() != View.VISIBLE;
                serverBox.setVisibility(show ? View.VISIBLE : View.GONE);
            }
        });

        testBtn = new Button(this);
        testBtn.setText("Probar TCP");
        testBtn.setBackgroundColor(Color.parseColor("#4A148C"));
        testBtn.setTextColor(Color.WHITE);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runTcpProbe();
            }
        });

        secRow.addView(serverToggleBtn, halfLeft);
        secRow.addView(testBtn, halfRight);
        root.addView(secRow);

        // Expandable Custom Server box
        serverBox = new LinearLayout(this);
        serverBox.setOrientation(LinearLayout.VERTICAL);
        serverBox.setBackgroundColor(Color.parseColor(COL_CARD));
        serverBox.setPadding(dp(12), dp(12), dp(12), dp(12));
        serverBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        sbLp.topMargin = dp(10);

        serverBox.addView(makeLabel("ID Server (vacio = publico " + RendezvousClient.DEFAULT_ID_SERVER + "):"));
        idServerInput = makeInput(prefs.getString("id_server", ""), RendezvousClient.DEFAULT_ID_SERVER, InputType.TYPE_CLASS_TEXT);
        serverBox.addView(idServerInput, inputParams());

        serverBox.addView(makeLabel("Relay Server (opcional):"));
        relayServerInput = makeInput(prefs.getString("relay_server", ""), "Automatico desde ID Server", InputType.TYPE_CLASS_TEXT);
        serverBox.addView(relayServerInput, inputParams());

        serverBox.addView(makeLabel("Key publica del servidor (opcional):"));
        serverKeyInput = makeInput(prefs.getString("server_key", ""), "Clave publica por defecto", InputType.TYPE_CLASS_TEXT);
        serverBox.addView(serverKeyInput, inputParams());

        root.addView(serverBox, sbLp);

        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#DFC8F2"));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        logView.setBackgroundColor(Color.parseColor(COL_LOG_BG));
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        logLp.topMargin = dp(14);
        root.addView(logView, logLp);

        setContentView(scroll);
        clearInputFocusAndHideKeyboard();
        refreshSavedSessions();
        runSelfCheck();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSavedSessions();
        clearInputFocusAndHideKeyboard();
    }

    private void clearInputFocusAndHideKeyboard() {
        if (root != null) {
            root.requestFocus();
        }
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && targetInput != null) {
                imm.hideSoftInputFromWindow(targetInput.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void refreshSavedSessions() {
        List<SavedSession> sessions = SavedSessionStore.load(this);
        sessionsListContainer.removeAllViews();
        if (sessions.isEmpty()) {
            sessionsSection.setVisibility(View.GONE);
            return;
        }
        sessionsSection.setVisibility(View.VISIBLE);

        for (final SavedSession entry : sessions) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackgroundColor(Color.parseColor(COL_CARD));
            card.setPadding(dp(12), dp(9), dp(10), dp(9));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            cLp.bottomMargin = dp(6);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            infoCol.setClickable(true);
            infoCol.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applySavedSession(entry);
                    clearInputFocusAndHideKeyboard();
                    appendLog("\n-> Sesion cargada: " + entry.target);
                }
            });

            String headline = !entry.label.isEmpty() && !entry.label.equalsIgnoreCase(entry.target)
                    ? entry.label + "  •  " + entry.target
                    : entry.target;
            TextView titleTv = new TextView(this);
            titleTv.setText(headline);
            titleTv.setTextColor(Color.WHITE);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(titleTv);

            String kindTag = RendezvousClient.isDirectAddress(entry.target) ? "LAN" : "ID";
            String pwTag = !entry.password.isEmpty() ? "Clave guardada" : "Sin clave";
            String audTag = entry.audio ? "Audio ON" : "Audio OFF";
            TextView metaTv = new TextView(this);
            metaTv.setText("[" + kindTag + "]  " + pwTag + "  •  " + audTag);
            metaTv.setTextColor(Color.parseColor("#BA68C8"));
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            infoCol.addView(metaTv);

            card.addView(infoCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button renameBtn = makeSmallBtn("Nombre", COL_SECONDARY, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    promptRenameSession(entry);
                }
            });
            LinearLayout.LayoutParams rnLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
            rnLp.leftMargin = dp(6);
            card.addView(renameBtn, rnLp);

            Button goBtn = makeSmallBtn("Conectar", COL_PRIMARY_BRIGHT, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applySavedSession(entry);
                    launchSession();
                }
            });
            LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
            goLp.leftMargin = dp(6);
            card.addView(goBtn, goLp);

            Button delBtn = makeSmallBtn("X", "#4A1B3D", new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    SavedSessionStore.delete(MainActivity.this, entry.target);
                    refreshSavedSessions();
                }
            });
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(dp(34), dp(34));
            delLp.leftMargin = dp(6);
            card.addView(delBtn, delLp);

            sessionsListContainer.addView(card, cLp);
        }
    }

    private void promptRenameSession(final SavedSession entry) {
        final EditText input = makeInput(
                entry.label,
                "Nombre visual (ej. PC Trabajo, Casa)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
        );
        input.setSelection(input.getText().length());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(4));
        box.addView(input);

        new AlertDialog.Builder(this)
                .setTitle("Nombre de sesion")
                .setMessage("Identificador para " + entry.target + " (no cambia credenciales):")
                .setView(box)
                .setPositiveButton("Guardar", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String newName = input.getText().toString().trim();
                        SavedSessionStore.rename(MainActivity.this, entry.target, newName);
                        if (SavedSessionStore.normalizeKey(targetInput.getText().toString())
                                .equals(SavedSessionStore.normalizeKey(entry.target))) {
                            aliasInput.setText(newName);
                        }
                        refreshSavedSessions();
                        clearInputFocusAndHideKeyboard();
                    }
                })
                .setNegativeButton("Cancelar", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clearInputFocusAndHideKeyboard();
                    }
                })
                .show();
    }

    private void applySavedSession(SavedSession entry) {
        aliasInput.setText(entry.customLabel ? entry.label : "");
        targetInput.setText(entry.target);
        passwordInput.setText(entry.password);
        rememberPwCheck.setChecked(!entry.password.isEmpty());
        enableAudioCheck.setChecked(entry.audio);

        if (entry.qualityVal == MessageOuterClass.ImageQuality.Low_VALUE) {
            qualitySpinner.setSelection(1);
        } else if (entry.qualityVal == MessageOuterClass.ImageQuality.Best_VALUE) {
            qualitySpinner.setSelection(2);
        } else {
            qualitySpinner.setSelection(0);
        }

        if (entry.codecVal == MessageOuterClass.SupportedDecoding.PreferCodec.VP8_VALUE) {
            codecSpinner.setSelection(1);
        } else if (entry.codecVal == MessageOuterClass.SupportedDecoding.PreferCodec.Auto_VALUE) {
            codecSpinner.setSelection(2);
        } else {
            codecSpinner.setSelection(0);
        }

        idServerInput.setText(entry.idServer);
        relayServerInput.setText(entry.relayServer);
        serverKeyInput.setText(entry.serverKey);
    }

    private void launchSession() {
        String alias = aliasInput.getText().toString().trim();
        String raw = targetInput.getText().toString().trim();
        if (raw.isEmpty()) {
            appendLog("ERROR: Escribe la IP de tu PC o tu ID de RustDesk.");
            return;
        }
        String pw = passwordInput.getText().toString();
        boolean remember = rememberPwCheck.isChecked();
        boolean audio = enableAudioCheck.isChecked();
        String idSrv = idServerInput.getText().toString().trim();
        String relaySrv = relayServerInput.getText().toString().trim();
        String srvKey = serverKeyInput.getText().toString().trim();

        int qIdx = qualitySpinner.getSelectedItemPosition();
        int qualityVal = qIdx == 1 ? MessageOuterClass.ImageQuality.Low_VALUE
                : qIdx == 2 ? MessageOuterClass.ImageQuality.Best_VALUE
                : MessageOuterClass.ImageQuality.Balanced_VALUE;

        int cIdx = codecSpinner.getSelectedItemPosition();
        int codecVal = cIdx == 1 ? MessageOuterClass.SupportedDecoding.PreferCodec.VP8_VALUE
                : cIdx == 2 ? MessageOuterClass.SupportedDecoding.PreferCodec.Auto_VALUE
                : MessageOuterClass.SupportedDecoding.PreferCodec.H264_VALUE;

        SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        ed.putString("last_alias", alias);
        ed.putString("last_host", raw);
        ed.putBoolean("remember_pw", remember);
        ed.putBoolean("enable_audio", audio);
        ed.putString("id_server", idSrv);
        ed.putString("relay_server", relaySrv);
        ed.putString("server_key", srvKey);
        if (remember) {
            ed.putString("last_pw", pw);
        } else {
            ed.remove("last_pw");
        }
        ed.apply();

        SavedSessionStore.saveOrUpdate(this, new SavedSession(
                raw, alias, remember ? pw : "", qualityVal, codecVal, audio,
                idSrv, relaySrv, srvKey, System.currentTimeMillis(), !alias.isEmpty()
        ));

        clearInputFocusAndHideKeyboard();

        Intent intent = new Intent(this, SessionActivity.class);
        intent.putExtra(SessionActivity.EXTRA_TARGET, raw);
        intent.putExtra(SessionActivity.EXTRA_PASSWORD, pw);
        intent.putExtra(SessionActivity.EXTRA_QUALITY, qualityVal);
        intent.putExtra(SessionActivity.EXTRA_CODEC, codecVal);
        intent.putExtra(SessionActivity.EXTRA_AUDIO, audio);
        intent.putExtra(SessionActivity.EXTRA_ID_SERVER, idSrv);
        intent.putExtra(SessionActivity.EXTRA_RELAY_SERVER, relaySrv);
        intent.putExtra(SessionActivity.EXTRA_SERVER_KEY, srvKey);
        startActivity(intent);
    }

    private Button makeSmallBtn(String label, String bgHex, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setPadding(dp(10), dp(2), dp(10), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(click);
        return b;
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#F3E5F5"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return tv;
    }

    private EditText makeInput(String text, String hint, int inputType) {
        EditText et = new EditText(this);
        et.setText(text);
        et.setHint(hint);
        et.setInputType(inputType);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#9575CD"));
        et.setBackgroundColor(Color.parseColor(COL_INPUT));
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
        sb.append("=== LiteDesk v1.0 listo ===\n");
        sb.append(" * Red local: escribe IP:21118 (ej. 192.168.1.50:21118)\n");
        sb.append(" * Internet/NAT: escribe tu ID RustDesk de 9 digitos\n");
        sb.append(" * Alias por sesion + Zoom local 4 dedos + Audio + Puntero + Shift\n\n");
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
        final String raw = targetInput.getText().toString().trim();
        testBtn.setEnabled(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String host;
                int port;
                if (RendezvousClient.isDirectAddress(raw)) {
                    String[] hp = RendezvousClient.splitHostPort(raw, 21118);
                    host = hp[0];
                    port = Integer.parseInt(hp[1]);
                } else {
                    String customId = idServerInput.getText().toString().trim();
                    String srv = customId.isEmpty() ? RendezvousClient.DEFAULT_ID_SERVER : customId;
                    String[] hp = RendezvousClient.splitHostPort(srv, RendezvousClient.DEFAULT_RENDEZVOUS_PORT);
                    host = hp[0];
                    port = Integer.parseInt(hp[1]);
                }
                appendLog("\n-> Probando TCP hacia " + host + ":" + port + " ...");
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
