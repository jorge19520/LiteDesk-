package com.litedesk.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.litedesk.app.protocol.RustDeskSession;
import com.litedesk.app.video.VideoDecoder;

import hbb.MessageOuterClass;

/**
 * Fullscreen hardware-decoded remote desktop viewer (Phase 3 MVP).
 */
public class SessionActivity extends Activity implements SurfaceHolder.Callback,
        RustDeskSession.Listener, VideoDecoder.StatsListener {

    public static final String EXTRA_HOST = "host";
    public static final String EXTRA_PORT = "port";
    public static final String EXTRA_PASSWORD = "password";
    public static final String EXTRA_QUALITY = "quality";
    public static final String EXTRA_CODEC = "codec";

    private FrameLayout rootLayout;
    private SurfaceView surfaceView;
    private TextView hudText;
    private TextView overlayStatus;
    private LinearLayout hudBar;

    private VideoDecoder videoDecoder;
    private RustDeskSession session;

    private String peerName = "";
    private int remoteWidth = 1280;
    private int remoteHeight = 720;
    private long lastRttMs = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        enterImmersive();

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
        );
        rootLayout.addView(surfaceView, svLp);
        surfaceView.getHolder().addCallback(this);

        // Centered status overlay (hidden once video frames render)
        overlayStatus = new TextView(this);
        overlayStatus.setText("Iniciando sesion...");
        overlayStatus.setTextColor(Color.WHITE);
        overlayStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        overlayStatus.setBackgroundColor(Color.parseColor("#CC11161D"));
        overlayStatus.setPadding(dp(20), dp(14), dp(20), dp(14));
        FrameLayout.LayoutParams ovLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        rootLayout.addView(overlayStatus, ovLp);

        // Compact top translucent HUD bar
        hudBar = new LinearLayout(this);
        hudBar.setOrientation(LinearLayout.HORIZONTAL);
        hudBar.setGravity(Gravity.CENTER_VERTICAL);
        hudBar.setBackgroundColor(Color.parseColor("#99000000"));
        hudBar.setPadding(dp(10), dp(4), dp(10), dp(4));

        hudText = new TextView(this);
        hudText.setText("LiteDesk | Conectando...");
        hudText.setTextColor(Color.parseColor("#81D4FA"));
        hudText.setTypeface(Typeface.MONOSPACE);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hudBar.addView(hudText);

        Button refreshBtn = new Button(this);
        refreshBtn.setText("Refrescar");
        refreshBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        refreshBtn.setTextColor(Color.WHITE);
        refreshBtn.setBackgroundColor(Color.parseColor("#0277BD"));
        refreshBtn.setPadding(dp(10), dp(2), dp(10), dp(2));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
        );
        btnLp.leftMargin = dp(10);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) {
                    session.requestRefreshVideo();
                }
            }
        });
        hudBar.addView(refreshBtn, btnLp);

        Button exitBtn = new Button(this);
        exitBtn.setText("Salir");
        exitBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        exitBtn.setTextColor(Color.WHITE);
        exitBtn.setBackgroundColor(Color.parseColor("#C62828"));
        exitBtn.setPadding(dp(10), dp(2), dp(10), dp(2));
        exitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        hudBar.addView(exitBtn, btnLp);

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.RIGHT
        );
        hudLp.topMargin = dp(6);
        hudLp.rightMargin = dp(8);
        rootLayout.addView(hudBar, hudLp);

        setContentView(rootLayout);

        String host = getIntent().getStringExtra(EXTRA_HOST);
        int port = getIntent().getIntExtra(EXTRA_PORT, 21118);
        String password = getIntent().getStringExtra(EXTRA_PASSWORD);
        int qualityVal = getIntent().getIntExtra(EXTRA_QUALITY, MessageOuterClass.ImageQuality.Balanced_VALUE);
        int codecVal = getIntent().getIntExtra(EXTRA_CODEC, MessageOuterClass.SupportedDecoding.PreferCodec.H264_VALUE);

        MessageOuterClass.ImageQuality quality = MessageOuterClass.ImageQuality.forNumber(qualityVal);
        MessageOuterClass.SupportedDecoding.PreferCodec prefer =
                MessageOuterClass.SupportedDecoding.PreferCodec.forNumber(codecVal);

        videoDecoder = new VideoDecoder(this);
        RustDeskSession.Config cfg = new RustDeskSession.Config(host, port, password, quality, prefer);
        session = new RustDeskSession(cfg, videoDecoder, this);
    }

    private void enterImmersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersive();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        videoDecoder.setSurface(holder.getSurface());
        session.start();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        videoDecoder.setSurface(holder.getSurface());
        applyAspectFit();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        videoDecoder.setSurface(null);
    }

    private void applyAspectFit() {
        rootLayout.post(new Runnable() {
            @Override
            public void run() {
                int parentW = rootLayout.getWidth();
                int parentH = rootLayout.getHeight();
                if (parentW <= 0 || parentH <= 0 || remoteWidth <= 0 || remoteHeight <= 0) {
                    return;
                }
                float scale = Math.min((float) parentW / remoteWidth, (float) parentH / remoteHeight);
                int targetW = Math.round(remoteWidth * scale);
                int targetH = Math.round(remoteHeight * scale);
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
                if (lp.width != targetW || lp.height != targetH) {
                    lp.width = targetW;
                    lp.height = targetH;
                    lp.gravity = Gravity.CENTER;
                    surfaceView.setLayoutParams(lp);
                }
            }
        });
    }

    @Override
    public void onStatus(final String status) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText(status);
                overlayStatus.setVisibility(View.VISIBLE);
                hudText.setText("LiteDesk | " + status);
            }
        });
    }

    @Override
    public void onConnected(final String peerName, final int width, final int height) {
        this.peerName = peerName;
        this.remoteWidth = width;
        this.remoteHeight = height;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Conectado a " + peerName + " (" + width + "x" + height + "). Esperando video...");
                hudText.setText(peerName + " | " + width + "x" + height);
                applyAspectFit();
            }
        });
    }

    @Override
    public void onResolutionChanged(final int width, final int height) {
        this.remoteWidth = width;
        this.remoteHeight = height;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                applyAspectFit();
            }
        });
    }

    @Override
    public void onLatency(final long rttMs) {
        this.lastRttMs = rttMs;
    }

    @Override
    public void onError(final String error) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Error: " + error);
                overlayStatus.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onDisconnected(final String reason) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Desconectado: " + reason);
                overlayStatus.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onVideoStats(final String codecLabel, final int width, final int height, final int fps) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setVisibility(View.GONE);
                String rtt = lastRttMs > 0 ? " | " + lastRttMs + "ms" : "";
                hudText.setText(peerName + " | " + codecLabel + " " + width + "x" + height
                        + " | " + fps + " fps" + rtt);
            }
        });
    }

    @Override
    public void onDecoderError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Decodificador: " + message);
                overlayStatus.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (session != null) {
            session.stop();
        }
        if (videoDecoder != null) {
            videoDecoder.release();
        }
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
