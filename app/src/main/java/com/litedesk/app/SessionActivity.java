package com.litedesk.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.litedesk.app.audio.AudioPlayer;
import com.litedesk.app.data.SavedSessionStore;
import com.litedesk.app.protocol.InputProtocol;
import com.litedesk.app.protocol.RustDeskSession;
import com.litedesk.app.video.CursorOverlayView;
import com.litedesk.app.video.VideoDecoder;
import com.litedesk.app.video.ZoomViewport;

import java.util.ArrayList;
import java.util.List;

import hbb.MessageOuterClass;

/**
 * Fullscreen hardware-decoded remote desktop viewer, Opus audio player,
 * remote PC cursor overlay, auto-refresh on resume, and touch/keyboard controller.
 */
public class SessionActivity extends Activity implements SurfaceHolder.Callback,
        RustDeskSession.Listener, VideoDecoder.StatsListener {

    public static final String EXTRA_TARGET = "target";
    public static final String EXTRA_PASSWORD = "password";
    public static final String EXTRA_QUALITY = "quality";
    public static final String EXTRA_CODEC = "codec";
    public static final String EXTRA_AUDIO = "audio";
    public static final String EXTRA_ID_SERVER = "id_server";
    public static final String EXTRA_RELAY_SERVER = "relay_server";
    public static final String EXTRA_SERVER_KEY = "server_key";

    private static final long LONG_PRESS_MS = 450;
    private static final long DOUBLE_TAP_MS = 450;
    private static final long MOVE_THROTTLE_MS = 16;
    private static final long[] REFRESH_RETRY_DELAYS_MS = {300L, 650L, 1200L, 2000L};
    private static final String SENTINEL = " ";

    private static final String COL_PANEL = "#E6150E26";
    private static final String COL_BTN_NEUTRAL = "#3A2861";
    private static final String COL_BTN_PURPLE = "#7B1FA2";
    private static final String COL_BTN_ACTIVE = "#8E24AA";

    private FrameLayout rootLayout;
    private FrameLayout viewportLayer;
    private SurfaceView surfaceView;
    private CursorOverlayView cursorOverlayView;
    private final ZoomViewport zoomViewport = new ZoomViewport();
    private TextView hudText;
    private LinearLayout overlayContainer;
    private TextView overlayStatus;
    private Button reconnectBtn;
    private LinearLayout expandedTools;
    private Button toggleMenuBtn;
    private Button modeBtn;
    private Button audioBtn;
    private Button cursorBtn;
    private Button zoomBtn;
    private Button rightClickBtn;
    private Button shiftBtn;
    private Button ctrlBtn;
    private Button altBtn;
    private Button monitorBtn;
    private LinearLayout keyboardBar;
    private EditText keyboardInput;

    private VideoDecoder videoDecoder;
    private AudioPlayer audioPlayer;
    private RustDeskSession.Config baseConfig;
    private RustDeskSession session;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private String peerName = "";
    private boolean sessionEncrypted = false;
    private boolean sessionStarted = false;
    private boolean surfaceReady = false;
    private boolean userExiting = false;
    private int refreshRetryCount = 0;

    private int displayOffsetX = 0;
    private int displayOffsetY = 0;
    private int remoteWidth = 1280;
    private int remoteHeight = 720;
    private long lastRttMs = 0;

    // Input & toolbar state
    private boolean toolsExpanded = false;
    private boolean trackpadMode = false;
    private boolean nextTapRightClick = false;
    private boolean stickyShift = false;
    private boolean stickyCtrl = false;
    private boolean stickyAlt = false;
    private boolean updatingSentinel = false;
    private boolean audioOn = true;
    private boolean cursorOn = true;

    private int cursorX = 640;
    private int cursorY = 360;

    // Touch gesture tracking
    private float downX, downY;
    private float lastX, lastY;
    private float twoFingerLastX, twoFingerLastY;
    private float scrollAccumX = 0f, scrollAccumY = 0f;
    private int maxPointers = 0;
    private boolean isDragging = false;
    private boolean isLeftDown = false;
    private boolean longPressTriggered = false;
    private boolean twoFingerMoved = false;
    private boolean fourFingerZoomActive = false;
    private float fourPrevCx = 0f;
    private float fourPrevCy = 0f;
    private float fourPrevRadius = 0f;
    private long lastMoveSentMs = 0;
    private long lastLeftTapMs = 0;
    private float lastLeftTapSurfaceX = 0f;
    private float lastLeftTapSurfaceY = 0f;
    private int lastLeftTapRemoteX = 0;
    private int lastLeftTapRemoteY = 0;
    private int touchSlopPx;
    private int doubleTapSlopPx;

    private final Runnable refreshRetryRunnable = new Runnable() {
        @Override
        public void run() {
            if (userExiting || !surfaceReady || session == null || !session.isRunning()) {
                return;
            }
            if (videoDecoder != null && videoDecoder.hasRenderedOnCurrentSurface()) {
                return;
            }
            session.requestRefreshVideo();
            if (refreshRetryCount < REFRESH_RETRY_DELAYS_MS.length) {
                long delay = REFRESH_RETRY_DELAYS_MS[refreshRetryCount++];
                mainHandler.postDelayed(this, delay);
            }
        }
    };

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (isDragging || maxPointers > 1 || session == null) return;
            longPressTriggered = true;
            if (trackpadMode) {
                isLeftDown = true;
                updateLocalCursor(cursorX, cursorY);
                session.sendMouseMove(cursorX, cursorY);
                session.sendMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, true, cursorX, cursorY, consumeModifiers());
                showBriefHud("Arrastrando...");
            } else {
                int[] rc = mapTouch(downX, downY);
                updateLocalCursor(rc[0], rc[1]);
                session.sendMouseClick(InputProtocol.MOUSE_BUTTON_RIGHT, rc[0], rc[1], consumeModifiers());
                showBriefHud("Clic derecho");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        enterImmersive();

        touchSlopPx = dp(18);
        doubleTapSlopPx = dp(40);
        audioOn = getIntent().getBooleanExtra(EXTRA_AUDIO, true);

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);

        viewportLayer = new FrameLayout(this);
        viewportLayer.setBackgroundColor(Color.BLACK);
        rootLayout.addView(viewportLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        viewportLayer.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return handleSurfaceTouch(event);
            }
        });

        surfaceView = new SurfaceView(this);
        FrameLayout.LayoutParams svLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.TOP | Gravity.LEFT
        );
        viewportLayer.addView(surfaceView, svLp);
        surfaceView.getHolder().addCallback(this);

        cursorOverlayView = new CursorOverlayView(this);
        FrameLayout.LayoutParams curLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.TOP | Gravity.LEFT
        );
        viewportLayer.addView(cursorOverlayView, curLp);

        overlayContainer = new LinearLayout(this);
        overlayContainer.setOrientation(LinearLayout.VERTICAL);
        overlayContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        overlayContainer.setBackgroundColor(Color.parseColor(COL_PANEL));
        overlayContainer.setPadding(dp(20), dp(14), dp(20), dp(14));

        overlayStatus = new TextView(this);
        overlayStatus.setText("Iniciando sesion...");
        overlayStatus.setTextColor(Color.WHITE);
        overlayStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        overlayContainer.addView(overlayStatus);

        reconnectBtn = makeToolBtn("Reconectar", COL_BTN_ACTIVE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reconnectSession();
            }
        });
        reconnectBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams recLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
        );
        recLp.topMargin = dp(10);
        overlayContainer.addView(reconnectBtn, recLp);

        rootLayout.addView(overlayContainer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        ));

        buildFloatingToolbar();
        buildKeyboardBar();
        setContentView(rootLayout);

        String target = getIntent().getStringExtra(EXTRA_TARGET);
        String password = getIntent().getStringExtra(EXTRA_PASSWORD);
        int qualityVal = getIntent().getIntExtra(EXTRA_QUALITY, MessageOuterClass.ImageQuality.Balanced_VALUE);
        int codecVal = getIntent().getIntExtra(EXTRA_CODEC, MessageOuterClass.SupportedDecoding.PreferCodec.H264_VALUE);
        String idServer = getIntent().getStringExtra(EXTRA_ID_SERVER);
        String relayServer = getIntent().getStringExtra(EXTRA_RELAY_SERVER);
        String serverKey = getIntent().getStringExtra(EXTRA_SERVER_KEY);

        MessageOuterClass.ImageQuality quality = MessageOuterClass.ImageQuality.forNumber(qualityVal);
        MessageOuterClass.SupportedDecoding.PreferCodec prefer =
                MessageOuterClass.SupportedDecoding.PreferCodec.forNumber(codecVal);

        videoDecoder = new VideoDecoder(this);
        audioPlayer = new AudioPlayer();
        baseConfig = new RustDeskSession.Config(
                target, password, quality, prefer, audioOn, idServer, relayServer, serverKey
        );
        session = new RustDeskSession(baseConfig, videoDecoder, audioPlayer, this);
    }

    private void buildFloatingToolbar() {
        LinearLayout topContainer = new LinearLayout(this);
        topContainer.setOrientation(LinearLayout.VERTICAL);
        topContainer.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setBackgroundColor(Color.parseColor("#B3120B24"));
        headerRow.setPadding(dp(8), dp(3), dp(4), dp(3));

        hudText = new TextView(this);
        hudText.setText("LiteDesk");
        hudText.setTextColor(Color.parseColor("#E1BEE7"));
        hudText.setTypeface(Typeface.MONOSPACE);
        hudText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        headerRow.addView(hudText);

        toggleMenuBtn = makeToolBtn("Menu", COL_BTN_ACTIVE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toolsExpanded = !toolsExpanded;
                expandedTools.setVisibility(toolsExpanded ? View.VISIBLE : View.GONE);
                toggleMenuBtn.setText(toolsExpanded ? "Ocultar" : "Menu");
            }
        });
        headerRow.addView(toggleMenuBtn, btnParams(6));
        topContainer.addView(headerRow);

        expandedTools = new LinearLayout(this);
        expandedTools.setOrientation(LinearLayout.VERTICAL);
        expandedTools.setGravity(Gravity.CENTER_HORIZONTAL);
        expandedTools.setBackgroundColor(Color.parseColor(COL_PANEL));
        expandedTools.setPadding(dp(6), dp(6), dp(6), dp(6));
        expandedTools.setVisibility(View.GONE);

        // Row 1: Core session controls
        HorizontalScrollView scroll1 = new HorizontalScrollView(this);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        scroll1.addView(row1);

        row1.addView(makeToolBtn("Teclado", COL_BTN_PURPLE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleKeyboard();
            }
        }), btnParams(0));

        audioBtn = makeToolBtn(audioOn ? "Audio: ON" : "Audio: OFF",
                audioOn ? COL_BTN_ACTIVE : COL_BTN_NEUTRAL,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        audioOn = !audioOn;
                        if (session != null) {
                            session.setAudioEnabled(audioOn);
                        }
                        audioBtn.setText(audioOn ? "Audio: ON" : "Audio: OFF");
                        audioBtn.setBackgroundColor(Color.parseColor(audioOn ? COL_BTN_ACTIVE : COL_BTN_NEUTRAL));
                    }
                });
        row1.addView(audioBtn, btnParams(6));

        modeBtn = makeToolBtn("Modo: Tactil", "#5E35B1", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                trackpadMode = !trackpadMode;
                modeBtn.setText(trackpadMode ? "Modo: Mouse" : "Modo: Tactil");
                modeBtn.setBackgroundColor(Color.parseColor(trackpadMode ? COL_BTN_ACTIVE : "#5E35B1"));
            }
        });
        row1.addView(modeBtn, btnParams(6));

        cursorBtn = makeToolBtn("Cursor: ON", COL_BTN_ACTIVE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cursorOn = !cursorOn;
                if (cursorOverlayView != null) {
                    cursorOverlayView.setCursorEnabled(cursorOn);
                }
                if (session != null) {
                    session.setShowRemoteCursor(cursorOn);
                }
                cursorBtn.setText(cursorOn ? "Cursor: ON" : "Cursor: OFF");
                cursorBtn.setBackgroundColor(Color.parseColor(cursorOn ? COL_BTN_ACTIVE : COL_BTN_NEUTRAL));
            }
        });
        row1.addView(cursorBtn, btnParams(6));

        zoomBtn = makeToolBtn("Zoom 1x", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                zoomViewport.reset();
                applyZoomLayoutNow();
                updateZoomButton();
                showBriefHud("Zoom: 1.0x");
            }
        });
        zoomBtn.setVisibility(View.GONE);
        row1.addView(zoomBtn, btnParams(6));

        row1.addView(makeToolBtn("2x Clic", COL_BTN_PURPLE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) {
                    session.sendMouseDoubleClick(cursorX, cursorY, consumeModifiers());
                    showBriefHud("Doble clic");
                }
            }
        }), btnParams(6));

        rightClickBtn = makeToolBtn("Clic Der", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (trackpadMode) {
                    if (session != null) {
                        session.sendMouseClick(InputProtocol.MOUSE_BUTTON_RIGHT, cursorX, cursorY, consumeModifiers());
                    }
                } else {
                    nextTapRightClick = !nextTapRightClick;
                    rightClickBtn.setBackgroundColor(Color.parseColor(nextTapRightClick ? "#EF6C00" : COL_BTN_NEUTRAL));
                }
            }
        });
        row1.addView(rightClickBtn, btnParams(6));

        row1.addView(makeToolBtn("Pegar PC", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendTabletClipboardToPc();
            }
        }), btnParams(6));

        monitorBtn = makeToolBtn("Monitor", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) session.switchNextDisplay();
            }
        });
        monitorBtn.setVisibility(View.GONE);
        row1.addView(monitorBtn, btnParams(6));

        row1.addView(makeToolBtn("Refrescar", "#5E35B1", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) session.requestRefreshVideo();
            }
        }), btnParams(6));

        row1.addView(makeToolBtn("Salir", "#B71C4A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                userExiting = true;
                finish();
            }
        }), btnParams(6));

        expandedTools.addView(scroll1);

        // Row 2: Quick PC keys + sticky Shift/Ctrl/Alt modifiers
        HorizontalScrollView scroll2 = new HorizontalScrollView(this);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        scroll2.addView(row2);

        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        r2Lp.topMargin = dp(6);

        row2.addView(makeKeyBtn("Esc", MessageOuterClass.ControlKey.Escape), btnParams(0));
        row2.addView(makeKeyBtn("Tab", MessageOuterClass.ControlKey.Tab), btnParams(4));

        shiftBtn = makeToolBtn("Shift", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stickyShift = !stickyShift;
                updateModifierButtons();
            }
        });
        row2.addView(shiftBtn, btnParams(4));

        ctrlBtn = makeToolBtn("Ctrl", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stickyCtrl = !stickyCtrl;
                updateModifierButtons();
            }
        });
        row2.addView(ctrlBtn, btnParams(4));

        altBtn = makeToolBtn("Alt", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stickyAlt = !stickyAlt;
                updateModifierButtons();
            }
        });
        row2.addView(altBtn, btnParams(4));

        row2.addView(makeKeyBtn("Win", MessageOuterClass.ControlKey.Meta), btnParams(4));
        row2.addView(makeKeyBtn("Del", MessageOuterClass.ControlKey.Delete), btnParams(4));
        row2.addView(makeKeyBtn("Enter", MessageOuterClass.ControlKey.Return), btnParams(4));
        row2.addView(makeKeyBtn("<", MessageOuterClass.ControlKey.LeftArrow), btnParams(4));
        row2.addView(makeKeyBtn("^", MessageOuterClass.ControlKey.UpArrow), btnParams(4));
        row2.addView(makeKeyBtn("v", MessageOuterClass.ControlKey.DownArrow), btnParams(4));
        row2.addView(makeKeyBtn(">", MessageOuterClass.ControlKey.RightArrow), btnParams(4));
        row2.addView(makeKeyBtn("C+A+D", MessageOuterClass.ControlKey.CtrlAltDel), btnParams(4));

        expandedTools.addView(scroll2, r2Lp);
        topContainer.addView(expandedTools);

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        topLp.topMargin = dp(4);
        rootLayout.addView(topContainer, topLp);
    }

    private void sendTabletClipboardToPc() {
        if (session == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip()) {
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence cs = clip.getItemAt(0).coerceToText(this);
                if (cs != null && cs.length() > 0) {
                    session.sendClipboardText(cs.toString());
                    showBriefHud("Portapapeles enviado");
                    return;
                }
            }
        }
        showBriefHud("Portapapeles vacio");
    }

    private void buildKeyboardBar() {
        keyboardBar = new LinearLayout(this);
        keyboardBar.setOrientation(LinearLayout.HORIZONTAL);
        keyboardBar.setGravity(Gravity.CENTER_VERTICAL);
        keyboardBar.setBackgroundColor(Color.parseColor(COL_PANEL));
        keyboardBar.setPadding(dp(8), dp(6), dp(8), dp(6));
        keyboardBar.setVisibility(View.GONE);

        keyboardInput = new EditText(this);
        keyboardInput.setTextColor(Color.WHITE);
        keyboardInput.setHint("Escribe aqui para enviar texto al PC...");
        keyboardInput.setHintTextColor(Color.parseColor("#9575CD"));
        keyboardInput.setBackgroundColor(Color.parseColor("#251A3E"));
        keyboardInput.setPadding(dp(10), dp(6), dp(10), dp(6));
        keyboardInput.setSingleLine(true);
        keyboardInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        keyboardInput.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        resetSentinel();

        keyboardInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (updatingSentinel || session == null) return;
                String current = s.toString();
                if (current.length() == 0) {
                    session.sendControlKeyTap(MessageOuterClass.ControlKey.Backspace, consumeModifiers());
                    resetSentinel();
                } else {
                    String typed = current.startsWith(SENTINEL)
                            ? current.substring(SENTINEL.length())
                            : current;
                    if (typed.indexOf('\n') >= 0) {
                        String beforeEnter = typed.replace("\r", "").replace("\n", "");
                        if (!beforeEnter.isEmpty()) {
                            session.sendText(beforeEnter, consumeModifiers());
                        }
                        session.sendControlKeyTap(MessageOuterClass.ControlKey.Return, consumeModifiers());
                        resetSentinel();
                        hideKeyboard();
                    } else if (!typed.isEmpty()) {
                        session.sendText(typed, consumeModifiers());
                        resetSentinel();
                    } else if (!SENTINEL.equals(current)) {
                        resetSentinel();
                    }
                }
            }
        });

        keyboardInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                submitEnterAndCloseKeyboard();
                return true;
            }
        });

        keyboardInput.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && session != null) {
                    if (keyCode == KeyEvent.KEYCODE_ENTER) {
                        submitEnterAndCloseKeyboard();
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_DEL) {
                        session.sendControlKeyTap(MessageOuterClass.ControlKey.Backspace, consumeModifiers());
                        resetSentinel();
                        return true;
                    }
                }
                return false;
            }
        });

        keyboardBar.addView(keyboardInput, new LinearLayout.LayoutParams(0, dp(38), 1f));

        keyboardBar.addView(makeToolBtn("Borrar", COL_BTN_NEUTRAL, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) {
                    session.sendControlKeyTap(MessageOuterClass.ControlKey.Backspace, consumeModifiers());
                }
            }
        }), btnParams(6));

        keyboardBar.addView(makeToolBtn("Enter", COL_BTN_ACTIVE, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitEnterAndCloseKeyboard();
            }
        }), btnParams(6));

        keyboardBar.addView(makeToolBtn("X", "#B71C4A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideKeyboard();
            }
        }), btnParams(6));

        rootLayout.addView(keyboardBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        ));
    }

    private void resetSentinel() {
        updatingSentinel = true;
        keyboardInput.setText(SENTINEL);
        keyboardInput.setSelection(SENTINEL.length());
        updatingSentinel = false;
    }

    private void toggleKeyboard() {
        if (keyboardBar.getVisibility() == View.VISIBLE) {
            hideKeyboard();
        } else {
            keyboardBar.setVisibility(View.VISIBLE);
            resetSentinel();
            keyboardInput.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(keyboardInput, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    private void submitEnterAndCloseKeyboard() {
        if (keyboardBar == null || keyboardBar.getVisibility() != View.VISIBLE) {
            return;
        }
        if (session != null) {
            session.sendControlKeyTap(MessageOuterClass.ControlKey.Return, consumeModifiers());
        }
        resetSentinel();
        hideKeyboard();
    }

    private void hideKeyboard() {
        keyboardBar.setVisibility(View.GONE);
        keyboardInput.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(keyboardInput.getWindowToken(), 0);
        }
        enterImmersive();
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!userExiting && keyboardBar != null && keyboardBar.getVisibility() != View.VISIBLE) {
                    enterImmersive();
                }
            }
        }, 120L);
    }

    private Button makeToolBtn(String label, String bgHex, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(click);
        return b;
    }

    private Button makeKeyBtn(String label, final MessageOuterClass.ControlKey key) {
        return makeToolBtn(label, "#281B45", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (session != null) {
                    session.sendControlKeyTap(key, consumeModifiers());
                }
            }
        });
    }

    private LinearLayout.LayoutParams btnParams(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
        );
        if (leftMarginDp > 0) {
            lp.leftMargin = dp(leftMarginDp);
        }
        return lp;
    }

    private void updateModifierButtons() {
        shiftBtn.setBackgroundColor(Color.parseColor(stickyShift ? "#EF6C00" : COL_BTN_NEUTRAL));
        ctrlBtn.setBackgroundColor(Color.parseColor(stickyCtrl ? "#EF6C00" : COL_BTN_NEUTRAL));
        altBtn.setBackgroundColor(Color.parseColor(stickyAlt ? "#EF6C00" : COL_BTN_NEUTRAL));
    }

    private List<MessageOuterClass.ControlKey> consumeModifiers() {
        List<MessageOuterClass.ControlKey> mods = new ArrayList<MessageOuterClass.ControlKey>();
        if (stickyShift) mods.add(MessageOuterClass.ControlKey.Shift);
        if (stickyCtrl) mods.add(MessageOuterClass.ControlKey.Control);
        if (stickyAlt) mods.add(MessageOuterClass.ControlKey.Alt);
        if (!mods.isEmpty()) {
            stickyShift = false;
            stickyCtrl = false;
            stickyAlt = false;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    updateModifierButtons();
                }
            });
        }
        return mods;
    }

    private boolean handleSurfaceTouch(MotionEvent event) {
        if (session == null) return false;
        int action = event.getActionMasked();
        int count = event.getPointerCount();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                lastX = downX;
                lastY = downY;
                maxPointers = 1;
                isDragging = false;
                isLeftDown = false;
                longPressTriggered = false;
                twoFingerMoved = false;
                fourFingerZoomActive = false;
                scrollAccumX = 0f;
                scrollAccumY = 0f;
                mainHandler.removeCallbacks(longPressRunnable);
                mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                maxPointers = Math.max(maxPointers, count);
                mainHandler.removeCallbacks(longPressRunnable);
                if (isLeftDown) {
                    session.sendMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, false, cursorX, cursorY, null);
                    isLeftDown = false;
                }
                if (count >= 4) {
                    fourFingerZoomActive = true;
                    float[] stats = computeMultiTouchStats(event, count);
                    fourPrevCx = stats[0];
                    fourPrevCy = stats[1];
                    fourPrevRadius = stats[2];
                    return true;
                }
                if (count >= 2 && !fourFingerZoomActive) {
                    twoFingerLastX = (event.getX(0) + event.getX(1)) * 0.5f;
                    twoFingerLastY = (event.getY(0) + event.getY(1)) * 0.5f;
                    twoFingerMoved = false;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (count >= 4) {
                    fourFingerZoomActive = true;
                    float[] stats = computeMultiTouchStats(event, count);
                    float cx = stats[0];
                    float cy = stats[1];
                    float rad = stats[2];
                    zoomViewport.setBounds(viewportLayer.getWidth(), viewportLayer.getHeight(), remoteWidth, remoteHeight);
                    zoomViewport.applyFourFingerTransform(fourPrevCx, fourPrevCy, fourPrevRadius, cx, cy, rad);
                    fourPrevCx = cx;
                    fourPrevCy = cy;
                    fourPrevRadius = rad;
                    applyZoomLayoutNow();
                    updateZoomButton();
                    hudText.setText(String.format("%s | Zoom %.1fx (4 dedos)",
                            peerName.isEmpty() ? "LiteDesk" : peerName, zoomViewport.getScale()));
                    return true;
                }

                if (fourFingerZoomActive || maxPointers >= 4) {
                    return true;
                }

                if (count >= 2) {
                    float cx = (event.getX(0) + event.getX(1)) * 0.5f;
                    float cy = (event.getY(0) + event.getY(1)) * 0.5f;
                    float dx = cx - twoFingerLastX;
                    float dy = cy - twoFingerLastY;
                    twoFingerLastX = cx;
                    twoFingerLastY = cy;
                    if (Math.abs(dx) > 2 || Math.abs(dy) > 2) {
                        twoFingerMoved = true;
                    }
                    scrollAccumX += dx;
                    scrollAccumY += dy;
                    float step = dp(24);
                    int wheelY = (int) (scrollAccumY / step);
                    int wheelX = (int) (scrollAccumX / step);
                    if (wheelY != 0 || wheelX != 0) {
                        scrollAccumY -= wheelY * step;
                        scrollAccumX -= wheelX * step;
                        session.sendMouseWheel(wheelX, wheelY, consumeModifiers());
                    }
                    return true;
                }

                if (maxPointers > 1) return true;

                float x = event.getX();
                float y = event.getY();
                float distFromDown = (float) Math.hypot(x - downX, y - downY);
                if (!isDragging && distFromDown > touchSlopPx) {
                    isDragging = true;
                    mainHandler.removeCallbacks(longPressRunnable);
                    if (!trackpadMode && !longPressTriggered) {
                        int[] startCoord = mapTouch(downX, downY);
                        updateLocalCursor(startCoord[0], startCoord[1]);
                        session.sendMouseMove(cursorX, cursorY);
                        session.sendMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, true, cursorX, cursorY, consumeModifiers());
                        isLeftDown = true;
                    }
                }

                if (isDragging || (trackpadMode && isLeftDown)) {
                    long now = System.currentTimeMillis();
                    if (now - lastMoveSentMs >= MOVE_THROTTLE_MS) {
                        lastMoveSentMs = now;
                        if (trackpadMode) {
                            int viewW = Math.max(1, zoomViewport.getViewW() > 0 ? zoomViewport.getViewW() : surfaceView.getWidth());
                            int viewH = Math.max(1, zoomViewport.getViewH() > 0 ? zoomViewport.getViewH() : surfaceView.getHeight());
                            float scaleX = (float) remoteWidth / viewW * 1.35f;
                            float scaleY = (float) remoteHeight / viewH * 1.35f;
                            int nx = clamp(cursorX + Math.round((x - lastX) * scaleX),
                                    displayOffsetX, displayOffsetX + remoteWidth - 1);
                            int ny = clamp(cursorY + Math.round((y - lastY) * scaleY),
                                    displayOffsetY, displayOffsetY + remoteHeight - 1);
                            updateLocalCursor(nx, ny);
                            session.sendMouseMove(cursorX, cursorY);
                        } else {
                            int[] rc = mapTouch(x, y);
                            updateLocalCursor(rc[0], rc[1]);
                            session.sendMouseMove(cursorX, cursorY);
                        }
                        lastX = x;
                        lastY = y;
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mainHandler.removeCallbacks(longPressRunnable);
                if (fourFingerZoomActive || maxPointers >= 4) {
                    zoomViewport.snapToUnitIfClose();
                    applyZoomLayoutNow();
                    updateZoomButton();
                    fourFingerZoomActive = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    if (isLeftDown) {
                        session.sendMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, false, cursorX, cursorY, null);
                        isLeftDown = false;
                    }
                    return true;
                }

                if (maxPointers >= 2) {
                    if (!twoFingerMoved) {
                        int[] rc = trackpadMode ? new int[]{cursorX, cursorY} : mapTouch(downX, downY);
                        updateLocalCursor(rc[0], rc[1]);
                        session.sendMouseClick(InputProtocol.MOUSE_BUTTON_RIGHT, rc[0], rc[1], consumeModifiers());
                    }
                    return true;
                }

                if (isLeftDown) {
                    int[] rc = trackpadMode ? new int[]{cursorX, cursorY} : mapTouch(event.getX(), event.getY());
                    updateLocalCursor(rc[0], rc[1]);
                    session.sendMouseMove(cursorX, cursorY);
                    session.sendMouseButton(InputProtocol.MOUSE_BUTTON_LEFT, false, cursorX, cursorY, null);
                    isLeftDown = false;
                } else if (!isDragging && !longPressTriggered) {
                    int btn = nextTapRightClick ? InputProtocol.MOUSE_BUTTON_RIGHT : InputProtocol.MOUSE_BUTTON_LEFT;
                    if (nextTapRightClick) {
                        nextTapRightClick = false;
                        rightClickBtn.setBackgroundColor(Color.parseColor(COL_BTN_NEUTRAL));
                        lastLeftTapMs = 0L;
                    }
                    float upX = event.getX();
                    float upY = event.getY();
                    long now = System.currentTimeMillis();
                    if (btn == InputProtocol.MOUSE_BUTTON_LEFT) {
                        boolean withinWindow = (now - lastLeftTapMs) <= DOUBLE_TAP_MS;
                        boolean withinRadius = trackpadMode
                                || Math.hypot(upX - lastLeftTapSurfaceX, upY - lastLeftTapSurfaceY) <= doubleTapSlopPx;
                        if (withinWindow && withinRadius) {
                            // Snap second click to exact pixel of first tap so Windows recognizes double-click
                            int rx = trackpadMode ? cursorX : lastLeftTapRemoteX;
                            int ry = trackpadMode ? cursorY : lastLeftTapRemoteY;
                            lastLeftTapMs = 0L;
                            updateLocalCursor(rx, ry);
                            session.sendMouseClick(InputProtocol.MOUSE_BUTTON_LEFT, rx, ry, consumeModifiers());
                            showBriefHud("Doble clic");
                            return true;
                        }
                        int[] rc = trackpadMode ? new int[]{cursorX, cursorY} : mapTouch(upX, upY);
                        lastLeftTapMs = now;
                        lastLeftTapSurfaceX = upX;
                        lastLeftTapSurfaceY = upY;
                        lastLeftTapRemoteX = rc[0];
                        lastLeftTapRemoteY = rc[1];
                        updateLocalCursor(rc[0], rc[1]);
                        session.sendMouseClick(InputProtocol.MOUSE_BUTTON_LEFT, cursorX, cursorY, consumeModifiers());
                    } else {
                        int[] rc = trackpadMode ? new int[]{cursorX, cursorY} : mapTouch(upX, upY);
                        updateLocalCursor(rc[0], rc[1]);
                        session.sendMouseClick(btn, cursorX, cursorY, consumeModifiers());
                    }
                }
                return true;
        }
        return false;
    }

    private static float[] computeMultiTouchStats(MotionEvent event, int count) {
        float sumX = 0f;
        float sumY = 0f;
        for (int i = 0; i < count; i++) {
            sumX += event.getX(i);
            sumY += event.getY(i);
        }
        float cx = sumX / count;
        float cy = sumY / count;
        float sumDist = 0f;
        for (int i = 0; i < count; i++) {
            sumDist += (float) Math.hypot(event.getX(i) - cx, event.getY(i) - cy);
        }
        return new float[]{cx, cy, sumDist / count};
    }

    private void updateZoomButton() {
        if (zoomBtn == null) return;
        if (zoomViewport.isZoomed()) {
            zoomBtn.setVisibility(View.VISIBLE);
            zoomBtn.setText(String.format("Zoom %.1fx -> 1x", zoomViewport.getScale()));
            zoomBtn.setBackgroundColor(Color.parseColor("#EF6C00"));
        } else {
            zoomBtn.setVisibility(View.GONE);
        }
    }

    private void updateLocalCursor(int x, int y) {
        cursorX = x;
        cursorY = y;
        if (cursorOverlayView != null) {
            cursorOverlayView.setRemotePosition(x, y);
        }
    }

    private int[] mapTouch(float tx, float ty) {
        int viewW = zoomViewport.getViewW() > 0 ? zoomViewport.getViewW() : surfaceView.getWidth();
        int viewH = zoomViewport.getViewH() > 0 ? zoomViewport.getViewH() : surfaceView.getHeight();
        float localX = zoomViewport.getViewW() > 0 ? zoomViewport.toSurfaceLocalX(tx) : tx;
        float localY = zoomViewport.getViewH() > 0 ? zoomViewport.toSurfaceLocalY(ty) : ty;
        return InputProtocol.mapSurfaceToRemote(
                localX, localY,
                viewW, viewH,
                displayOffsetX, displayOffsetY,
                remoteWidth, remoteHeight
        );
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private void showBriefHud(final String note) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                hudText.setText(peerName + " | " + note);
            }
        });
    }

    private void scheduleAutoRefresh() {
        mainHandler.removeCallbacks(refreshRetryRunnable);
        refreshRetryCount = 0;
        if (userExiting || !surfaceReady || session == null || !session.isRunning()) {
            return;
        }
        session.requestRefreshVideo();
        long delay = REFRESH_RETRY_DELAYS_MS[refreshRetryCount++];
        mainHandler.postDelayed(refreshRetryRunnable, delay);
    }

    private void reconnectSession() {
        if (userExiting || baseConfig == null) {
            return;
        }
        mainHandler.removeCallbacks(refreshRetryRunnable);
        if (session != null) {
            session.stop();
        }
        if (videoDecoder != null) {
            videoDecoder.resetStreamState();
        }
        overlayStatus.setText("Reconectando...");
        reconnectBtn.setVisibility(View.GONE);
        overlayContainer.setVisibility(View.VISIBLE);

        RustDeskSession.Config cfg = new RustDeskSession.Config(
                baseConfig.target,
                baseConfig.password,
                baseConfig.quality,
                baseConfig.preferCodec,
                audioOn,
                baseConfig.customIdServer,
                baseConfig.customRelayServer,
                baseConfig.customKey
        );
        session = new RustDeskSession(cfg, videoDecoder, audioPlayer, this);
        sessionStarted = true;
        session.start();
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
    protected void onResume() {
        super.onResume();
        if (keyboardBar != null && keyboardBar.getVisibility() != View.VISIBLE) {
            enterImmersive();
        }
        if (surfaceReady && sessionStarted && session != null && session.isRunning()
                && videoDecoder != null && !videoDecoder.hasRenderedOnCurrentSurface()) {
            scheduleAutoRefresh();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyAspectFit();
        if (keyboardBar != null && keyboardBar.getVisibility() != View.VISIBLE) {
            enterImmersive();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && keyboardBar.getVisibility() != View.VISIBLE) {
            enterImmersive();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        videoDecoder.setSurface(holder.getSurface());
        applyAspectFit();
        if (!sessionStarted) {
            sessionStarted = true;
            session.start();
        } else if (session != null && session.isRunning()) {
            showBriefHud("Actualizando pantalla...");
            scheduleAutoRefresh();
        } else if (!userExiting) {
            reconnectSession();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surfaceReady = true;
        videoDecoder.setSurface(holder.getSurface());
        if (zoomViewport.getViewW() <= 0) {
            applyAspectFit();
        }
        if (sessionStarted && session != null && session.isRunning()
                && !videoDecoder.hasRenderedOnCurrentSurface()) {
            scheduleAutoRefresh();
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        mainHandler.removeCallbacks(refreshRetryRunnable);
        videoDecoder.setSurface(null);
    }

    private void applyAspectFit() {
        viewportLayer.post(new Runnable() {
            @Override
            public void run() {
                applyZoomLayoutNow();
            }
        });
    }

    private void applyZoomLayoutNow() {
        int parentW = viewportLayer.getWidth();
        int parentH = viewportLayer.getHeight();
        if (parentW <= 0 || parentH <= 0 || remoteWidth <= 0 || remoteHeight <= 0) {
            return;
        }
        zoomViewport.setBounds(parentW, parentH, remoteWidth, remoteHeight);
        int targetW = zoomViewport.getViewW();
        int targetH = zoomViewport.getViewH();
        int left = zoomViewport.getViewLeft();
        int top = zoomViewport.getViewTop();

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = targetW;
            lp.height = targetH;
            lp.leftMargin = left;
            lp.topMargin = top;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            surfaceView.setLayoutParams(lp);
        }
        if (cursorOverlayView != null) {
            FrameLayout.LayoutParams clp = (FrameLayout.LayoutParams) cursorOverlayView.getLayoutParams();
            if (clp.width != targetW || clp.height != targetH || clp.leftMargin != left || clp.topMargin != top) {
                clp.width = targetW;
                clp.height = targetH;
                clp.leftMargin = left;
                clp.topMargin = top;
                clp.gravity = Gravity.TOP | Gravity.LEFT;
                cursorOverlayView.setLayoutParams(clp);
            }
            cursorOverlayView.invalidate();
        }
    }

    @Override
    public void onStatus(final String status) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText(status);
                reconnectBtn.setVisibility(View.GONE);
                overlayContainer.setVisibility(View.VISIBLE);
                hudText.setText("LiteDesk | " + status);
            }
        });
    }

    @Override
    public void onConnected(final String peerName, final int dx, final int dy,
                            final int width, final int height, final int displayCount,
                            final boolean cursorEmbedded, final boolean encrypted) {
        this.peerName = peerName;
        this.sessionEncrypted = encrypted;
        this.displayOffsetX = dx;
        this.displayOffsetY = dy;
        this.remoteWidth = width;
        this.remoteHeight = height;
        this.cursorX = dx + width / 2;
        this.cursorY = dy + height / 2;
        if (baseConfig != null && peerName != null && !peerName.isEmpty()) {
            SavedSessionStore.updatePeerLabelIfNotCustom(SessionActivity.this, baseConfig.target, peerName);
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                String sec = encrypted ? " [E2E]" : " [LAN]";
                overlayStatus.setText("Conectado a " + peerName + sec + " (" + width + "x" + height + "). Esperando video...");
                reconnectBtn.setVisibility(View.GONE);
                overlayContainer.setVisibility(View.VISIBLE);
                hudText.setText(peerName + sec + " | " + width + "x" + height);
                monitorBtn.setVisibility(displayCount > 1 ? View.VISIBLE : View.GONE);
                if (cursorOverlayView != null) {
                    cursorOverlayView.setDisplayBounds(dx, dy, width, height);
                    cursorOverlayView.setCursorEmbedded(cursorEmbedded);
                    cursorOverlayView.setCursorEnabled(cursorOn);
                    cursorOverlayView.setRemotePosition(cursorX, cursorY);
                }
                applyAspectFit();
                if (surfaceReady && !videoDecoder.hasRenderedOnCurrentSurface()) {
                    scheduleAutoRefresh();
                }
            }
        });
    }

    @Override
    public void onResolutionChanged(final int dx, final int dy, final int width, final int height,
                                    final boolean cursorEmbedded) {
        this.displayOffsetX = dx;
        this.displayOffsetY = dy;
        this.remoteWidth = width;
        this.remoteHeight = height;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (cursorOverlayView != null) {
                    cursorOverlayView.setDisplayBounds(dx, dy, width, height);
                    cursorOverlayView.setCursorEmbedded(cursorEmbedded);
                }
                applyAspectFit();
            }
        });
    }

    @Override
    public void onCursorPosition(final int x, final int y) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isDragging && !isLeftDown) {
                    cursorX = x;
                    cursorY = y;
                    if (cursorOverlayView != null) {
                        cursorOverlayView.setRemotePosition(x, y);
                    }
                }
            }
        });
    }

    @Override
    public void onCursorData(final long id, final int hotX, final int hotY,
                             final int width, final int height, final byte[] colors) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (cursorOverlayView != null) {
                    cursorOverlayView.registerCursorData(id, hotX, hotY, width, height, colors);
                }
            }
        });
    }

    @Override
    public void onCursorId(final long id) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (cursorOverlayView != null) {
                    cursorOverlayView.selectCursorId(id);
                }
            }
        });
    }

    @Override
    public void onLatency(final long rttMs) {
        this.lastRttMs = rttMs;
    }

    @Override
    public void onRemoteClipboard(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("LiteDesk", text));
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    @Override
    public void onError(final String error) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Error: " + error);
                reconnectBtn.setVisibility(View.VISIBLE);
                overlayContainer.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onDisconnected(final String reason) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (userExiting || (session != null && session.isRunning())) {
                    return;
                }
                overlayStatus.setText("Desconectado: " + reason);
                reconnectBtn.setVisibility(View.VISIBLE);
                overlayContainer.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    public void onFirstFrameRendered() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                mainHandler.removeCallbacks(refreshRetryRunnable);
                overlayContainer.setVisibility(View.GONE);
                String sec = sessionEncrypted ? "E2E " : "";
                String rtt = lastRttMs > 0 ? " | " + lastRttMs + "ms" : "";
                hudText.setText(peerName + " | " + sec + remoteWidth + "x" + remoteHeight + rtt);
            }
        });
    }

    @Override
    public void onVideoStats(final String codecLabel, final int width, final int height, final int fps) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayContainer.setVisibility(View.GONE);
                String sec = sessionEncrypted ? "E2E " : "";
                String rtt = lastRttMs > 0 ? " | " + lastRttMs + "ms" : "";
                hudText.setText(peerName + " | " + sec + codecLabel + " " + width + "x" + height
                        + " | " + fps + "fps" + rtt);
            }
        });
    }

    @Override
    public void onDecoderError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                overlayStatus.setText("Decodificador: " + message);
                overlayContainer.setVisibility(View.VISIBLE);
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        userExiting = true;
        mainHandler.removeCallbacks(longPressRunnable);
        mainHandler.removeCallbacks(refreshRetryRunnable);
        if (cursorOverlayView != null) {
            cursorOverlayView.releaseBitmaps();
        }
        if (session != null) {
            session.stop();
        }
        if (audioPlayer != null) {
            audioPlayer.release();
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
