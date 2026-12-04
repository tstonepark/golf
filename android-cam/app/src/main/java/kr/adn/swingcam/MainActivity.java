package kr.adn.swingcam;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.content.ContentValues;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.util.Range;
import android.view.Gravity;
import android.view.Surface;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RendererCommon;
import org.webrtc.RtpParameters;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.SwingFrameUtil;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 스윙 카메라 (cam.html 대체 앱).
 * - 후면 기본 카메라 1080p 60fps, 셔터 속도 직접 지정(잔상 줄이기)
 * - 아이패드 분석 페이지(index.html)와 같은 연결 방식(PeerJS 신호 + WebRTC 직접 전송)
 * - 기울기·생존 신호를 cam.html 과 같은 형식으로 보냄 → 아이패드 쪽은 바꿀 것 없음
 */
public class MainActivity extends Activity {
    private static final String PFX = "adn-golfcoach-";
    private static final String REL = "https://github.com/tstonepark/golf/releases/download/swingcam/";
    private static final int W = 1920, H = 1080, FPS = 60;
    private boolean hs;                       // 고속(240fps) 모드
    private boolean wide;                     /* 광각 렌즈(정면 촬영 때 가까이서 전신이 들어오게) */
    private boolean wideHsOk = true;          /* 광각 렌즈가 240fps 고속을 지원하는지(기기마다 다름) */
    private android.widget.Button lensBtn;
    /* 촬영 기준: 기준으로 삼은 자세의 [몸 크기, 골반 x, 골반 y, 어깨너비 비율]을 렌즈·방향별로 기억하고, 설 때마다 같은 조건인지 안내한다 */
    private Button refBtn; private TextView guideTv; private volatile double[] setupNow = null; private volatile long setupAt = 0;
    private final double[][] setupHist = new double[20][]; private int setupIdx = 0;
    private RingRecorder rr; private Surface recSurface;
    private Button autoBtn; private boolean autoOn = true; private volatile int autoMode = 1; /* 0 끔 · 1 공을 칠 때만(동작+소리) · 2 동작만(빈 스윙 포함) · 3 스크린골프(동작+공 소리+스크린 맞는 소리) */ private volatile long lastSaveAt = 0; private Thread mic; private volatile boolean micRun = false;
    private int fwd = 0;                      // 고속일 때 아이패드로는 4장 중 1장만(60fps)
    private Button speedBtn, saveBtn;
    private static final long[] SHUTTERS = {0, 500, 1000, 2000};   // 0 = 자동, 나머지 1/n 초

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private TextView codeTv, statusTv, levelTv, infoTv;
    private Button shutterBtn, updBtn;
    private SurfaceViewRenderer preview;

    // 카메라
    private CameraManager cm;
    private HandlerThread camThread; private Handler camH;
    private CameraDevice cam; private CameraCaptureSession camSession;
    private int sensorOrientation = 90;
    private int shutterIdx;
    private volatile long autoExp = 0; private volatile int autoIso = 0;
    private volatile long curExp = 0; private volatile int curIso = 0;
    private Range<Integer> isoRange = new Range<>(50, 3200);

    // WebRTC
    private EglBase egl;
    private PeerConnectionFactory factory;
    private VideoSource vsrc; private VideoTrack vtrack;
    private SurfaceTextureHelper sth;
    private PeerJs pj; private String code;
    private String remote, dataId, mediaId;
    private PeerConnection dataPc, mediaPc; private DataChannel dc;
    private final List<IceCandidate> pendData = new ArrayList<>(), pendMedia = new ArrayList<>();
    private boolean dataRemoteSet = false, mediaRemoteSet = false;
    private long frames = 0, fpsT = 0, recCnt = 0, lastFwdNs = 0, lastMotNs = 0; private double camFps = 0; private volatile double recFps = 0;

    // 기울기
    private SensorManager sm;
    private final float[] grav = new float[3]; private int gravN = 0;
    private volatile Double pitch = null, roll = null;
    private volatile int devRot = 0;   // 폰을 시계방향으로 돌린 각도(0/90/180/270)
    private int videoRot() { return (sensorOrientation + devRot) % 360; }

    private int latest = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("swingcam", MODE_PRIVATE);
        shutterIdx = prefs.getInt("shutter", 2);
        hs = prefs.getBoolean("hs", false);
        wide = prefs.getBoolean("wide", false);
        autoMode = prefs.getInt("autoMode", prefs.getBoolean("auto", true) ? 1 : 0); autoOn = autoMode > 0;
        code = prefs.getString("code", null);
        if (code == null) newCode();
        buildUi();
        checkUpdate();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
        else startAll();
    }

    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startAll();
        else status("카메라 권한이 필요합니다. 설정 → 애플리케이션 → 스윙 카메라 → 권한", true);
    }

    // ---------- 화면 ----------
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(12, 21, 18));
        root.setPadding(24, 40, 24, 24);

        TextView t = tv("아이패드에 이 번호를 입력하세요", 18, Color.rgb(143, 163, 154)); t.setGravity(Gravity.CENTER);
        root.addView(t);
        codeTv = tv("------", 64, Color.rgb(255, 210, 63)); codeTv.setGravity(Gravity.CENTER); codeTv.setLetterSpacing(0.15f);
        root.addView(codeTv);
        statusTv = tv("준비 중…", 20, Color.WHITE); statusTv.setGravity(Gravity.CENTER);
        root.addView(statusTv);

        preview = new SurfaceViewRenderer(this);
        root.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (getResources().getDisplayMetrics().heightPixels * 0.30)));

        levelTv = tv("", 22, Color.WHITE); levelTv.setGravity(Gravity.CENTER);
        root.addView(levelTv);
        guideTv = tv("촬영 기준: 어드레스로 서면 안내가 나옵니다", 24, Color.WHITE); guideTv.setGravity(Gravity.CENTER);
        root.addView(guideTv);
        refBtn = btn("이 자리를 촬영 기준으로 저장"); refBtn.setOnClickListener(v -> {
            double[] m = setupNow; if (m == null || System.currentTimeMillis() - setupAt > 3000) { toast("어드레스 자세로 2초쯤 가만히 서 주세요"); return; }
            String k = refKey(m[3]); if (k == null) { toast("정면도 후면도 아닌 비스듬한 방향입니다. 폰 위치를 다시 잡아 주세요"); return; }
            prefs.edit().putString(k, m[0] + "," + m[1] + "," + m[2] + "," + m[3]).apply(); toast((k.endsWith("face") ? "정면" : "후면") + " · " + (wide ? "광각" : "기본 렌즈") + " 촬영 기준을 저장했습니다"); });
        refBtn.setOnLongClickListener(v -> { double[] m = setupNow; String k = m == null ? null : refKey(m[3]); if (k != null) { prefs.edit().remove(k).apply(); toast("이 방향의 촬영 기준을 지웠습니다"); } return true; });
        root.addView(refBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150));
        infoTv = tv("", 16, Color.rgb(143, 163, 154)); infoTv.setGravity(Gravity.CENTER);
        root.addView(infoTv);

        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        shutterBtn = btn(""); shutterBtn.setOnClickListener(v -> { shutterIdx = (shutterIdx + 1) % SHUTTERS.length; prefs.edit().putInt("shutter", shutterIdx).apply(); applyCapture(); updShutterBtn(); });
        Button nb = btn("번호 바꾸기"); nb.setOnClickListener(v -> { newCode(); restartSignal(); });
        row.addView(shutterBtn, new LinearLayout.LayoutParams(0, 170, 1));
        row.addView(nb, new LinearLayout.LayoutParams(0, 170, 1));
        root.addView(row);
        LinearLayout row2 = new LinearLayout(this); row2.setOrientation(LinearLayout.HORIZONTAL);
        speedBtn = btn(""); speedBtn.setOnClickListener(v -> { if (wide && !wideHsOk) { toast("광각 렌즈에서는 60fps만 됩니다"); return; } hs = !hs; prefs.edit().putBoolean("hs", hs).apply(); updSpeedBtn(); restartSession(); });
        saveBtn = btn("지금 저장 (12초)"); saveBtn.setOnClickListener(v -> saveClip("수동", 12_000_000L));
        row2.addView(speedBtn, new LinearLayout.LayoutParams(0, 170, 1));
        row2.addView(saveBtn, new LinearLayout.LayoutParams(0, 170, 1));
        root.addView(row2);
        autoBtn = btn(""); autoBtn.setOnClickListener(v -> { final int[] ORD = {1, 3, 2, 0}; int k = 0; for (int i = 0; i < 4; i++) if (ORD[i] == autoMode) k = i; autoMode = ORD[(k + 1) % 4]; autoOn = autoMode > 0; prefs.edit().putInt("autoMode", autoMode).putBoolean("auto", autoOn).apply(); updAutoBtn(); });
        root.addView(autoBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150));
        lensBtn = btn(""); lensBtn.setOnClickListener(v -> { wide = !wide; prefs.edit().putBoolean("wide", wide).apply(); hs = prefs.getBoolean("hs", false); updLensBtn(); updSpeedBtn(); reopenCamera(); });
        root.addView(lensBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150));
        final Button benchBtn = btn("분석 속도 시험 (약 1분)");
        benchBtn.setOnClickListener(v -> { benchBtn.setEnabled(false); benchBtn.setText("속도 시험 중… 잠시만요");
            new Thread(() -> { String r; try { r = Bench.run(getApplicationContext(), line -> ui.post(() -> benchBtn.setText(line))); } catch (Throwable e) { r = "시험 실패: " + e; }
                final String res = r; ui.post(() -> { benchBtn.setEnabled(true); benchBtn.setText("분석 속도 시험 (약 1분)");
                    try { ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(android.content.ClipData.newPlainText("bench", res)); } catch (Exception ignore) {}
                    new android.app.AlertDialog.Builder(MainActivity.this).setTitle("분석 속도 (복사됨 · 채팅에 붙여넣기)").setMessage(res).setPositiveButton("확인", null).show(); }); }).start(); });
        root.addView(benchBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150));
        updBtn = btn("업데이트 확인 중…"); updBtn.setEnabled(false);
        root.addView(updBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 140));
        android.widget.ScrollView sv = new android.widget.ScrollView(this); sv.setFillViewport(true); sv.addView(root); setContentView(sv);   // 화면이 모자라면 겹치지 않고 스크롤
        codeTv.setText(code);
        updShutterBtn(); updSpeedBtn(); updAutoBtn(); updLensBtn();
    }
    private void updAutoBtn() { autoBtn.setText(autoMode == 1 ? "자동 저장: 공을 칠 때만" : autoMode == 3 ? "자동 저장: 스크린골프 (공+스크린 소리)" : autoMode == 2 ? "자동 저장: 빈 스윙도 포함" : "자동 저장: 끔"); }

    private void updLensBtn() { lensBtn.setText(!wide ? "렌즈: 기본 (1배)" : wideHsOk ? "렌즈: 광각 (가까이서 전신)" : "렌즈: 광각 · 이 폰은 광각에서 60fps만 됨"); }
    private void updSpeedBtn() { speedBtn.setText(hs ? "원본: 240fps 고속" : "원본: 60fps"); }
    private void updShutterBtn() {
        long s = SHUTTERS[shutterIdx];
        shutterBtn.setText(s == 0 ? "셔터: 자동" : "셔터: 1/" + s + "초");
    }

    private void status(String s, boolean bad) { ui.post(() -> { statusTv.setText(s); statusTv.setTextColor(bad ? Color.rgb(255, 138, 101) : Color.rgb(88, 214, 141)); }); }
    private TextView tv(String s, int sp, int c) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c); t.setPadding(6, 6, 6, 6); return t; }
    private Button btn(String s) { Button b = new Button(this); b.setText(s); b.setTextSize(18); return b; }
    private void toast(String s) { ui.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

    private void newCode() {
        int n = 100000 + new SecureRandom().nextInt(900000);
        code = String.valueOf(n);
        prefs.edit().putString("code", code).apply();
        if (codeTv != null) codeTv.setText(code);
    }

    // ---------- 시작 ----------
    private void startAll() {
        startMic();
        egl = EglBase.create();
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(getApplicationContext()).createInitializationOptions());
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        vsrc = factory.createVideoSource(false);
        vtrack = factory.createVideoTrack("swing0", vsrc);
        preview.init(egl.getEglBaseContext(), null);
        preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        vtrack.addSink(preview);

        sth = SurfaceTextureHelper.create("SwingCam", egl.getEglBaseContext());
        sth.setTextureSize(W, H);
        vsrc.getCapturerObserver().onCapturerStarted(true);
        sth.startListening(frame -> {
            frames++;
            { long now0 = System.currentTimeMillis();
              if (now0 - fpsT > 1000) { camFps = frames * 1000.0 / Math.max(1, now0 - fpsT); frames = 0;
                  if (rr != null) { long c = rr.encCount; recFps = (c - recCnt) * 1000.0 / Math.max(1, now0 - fpsT); recCnt = c; }
                  fpsT = now0; } }
            // 아이패드로는 최대 60fps만 (시간 기준: 미리보기 프레임이 드물게 와도 더 줄이지 않음)
            long tn = frame.getTimestampNs();
            if (tn - lastMotNs > 66_000_000L) { lastMotNs = tn; measureMotion(frame); }
            if (!watchBusy && !Analyzer.busy && anPending.get() == 0 && tn - lastWatchNs > 60_000_000L) { lastWatchNs = tn; watch(frame); }   /* 자동 저장이 꺼져 있어도 촬영 기준 안내를 위해 골퍼를 본다 */
            if (sending) return;
            if (hs && tn - lastFwdNs < 15_000_000L) return; lastFwdNs = tn;
            VideoFrame.Buffer nb = SwingFrameUtil.undoRotation(frame.getBuffer(), -sensorOrientation);
            VideoFrame f = new VideoFrame(nb, videoRot(), frame.getTimestampNs());
            vsrc.getCapturerObserver().onFrameCaptured(f);
            f.release();
        });

        camThread = new HandlerThread("cam"); camThread.start(); camH = new Handler(camThread.getLooper());
        openCamera();
        startTilt();
        restartSignal();
        ui.postDelayed(tick, 100);
    }

    // ---------- 카메라 ----------
    private String backCameraId() throws Exception {
        for (String id : cm.getCameraIdList()) {
            Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (f != null && f == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        return cm.getCameraIdList()[0];
    }

    /** 뒤쪽 카메라 중 초점거리가 가장 짧은(가장 넓게 찍히는) 것. 기본 카메라와 같으면 null */
    private String wideCameraId() throws Exception {
        String base = backCameraId(), best = null; float bf = 1e9f, basef = 1e9f;
        for (String id : cm.getCameraIdList()) {
            CameraCharacteristics c = cm.getCameraCharacteristics(id);
            Integer f = c.get(CameraCharacteristics.LENS_FACING); if (f == null || f != CameraCharacteristics.LENS_FACING_BACK) continue;
            float[] fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS); if (fl == null || fl.length == 0) continue;
            float m = fl[0]; for (float x : fl) m = Math.min(m, x);
            if (id.equals(base)) basef = m;
            if (m < bf) { bf = m; best = id; }
        }
        return best != null && !best.equals(base) && bf < basef * 0.85f ? best : null;
    }
    private boolean supports240(CameraCharacteristics c) {
        try {
            android.hardware.camera2.params.StreamConfigurationMap m = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP); if (m == null) return false;
            for (android.util.Size z : m.getHighSpeedVideoSizes()) if (z.getWidth() == W && z.getHeight() == H)
                for (Range<Integer> r : m.getHighSpeedVideoFpsRangesFor(z)) if (r.getUpper() >= 240) return true;
        } catch (Exception ignore) {}
        return false;
    }
    private void reopenCamera() {
        if (camH == null) return;
        camH.post(() -> {
            try { if (camSession != null) { camSession.stopRepeating(); camSession.close(); } } catch (Exception ignore) {}
            camSession = null;
            if (rr != null) { rr.stop(); rr = null; }
            try { if (cam != null) cam.close(); } catch (Exception ignore) {}
            cam = null;
            ui.postDelayed(this::openCamera, 300);
        });
    }

    private void openCamera() {
        cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        try {
            String id = backCameraId();
            if (wide) {
                String w = wideCameraId();
                if (w == null) { wide = false; prefs.edit().putBoolean("wide", false).apply(); toast("이 폰에서는 광각 카메라를 따로 열 수 없습니다"); }
                else { id = w;
                    /* 광각은 고속(240fps) 세션을 쓰지 않는다. 이 폰의 광각 카메라는 240fps를 지원한다고 답하지만 실제로는
                       4장이 4ms 간격으로 붙어서 나오고 54ms를 쉬는 묶음(초당 15묶음)으로 찍혀, 움직임이 초당 15장 수준으로만 담겼다. 일반 60fps로 찍는다. */
                    wideHsOk = false; if (hs) { hs = false; toast("광각 렌즈는 60fps로 찍습니다"); } }
                ui.post(() -> { updLensBtn(); updSpeedBtn(); });
            }
            CameraCharacteristics c = cm.getCameraCharacteristics(id);
            Integer so = c.get(CameraCharacteristics.SENSOR_ORIENTATION); if (so != null) sensorOrientation = so;
            Range<Integer> ir = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE); if (ir != null) isoRange = ir;
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { cam = d; createSession(); }
                @Override public void onDisconnected(CameraDevice d) { d.close(); cam = null; status("카메라가 다른 앱에 넘어갔습니다. 앱을 다시 여세요", true); }
                @Override public void onError(CameraDevice d, int e) { d.close(); cam = null; status("카메라 오류 " + e, true); }
            }, camH);
        } catch (Exception e) { status("카메라 열기 실패: " + e.getMessage(), true); }
    }

    private Surface camSurface;
    private void createSession() {
        try {
            SurfaceTexture st = sth.getSurfaceTexture();
            st.setDefaultBufferSize(W, H);
            if (camSurface == null) camSurface = new Surface(st);
            List<Surface> outs = new ArrayList<>(); outs.add(camSurface);
            try { rr = new RingRecorder(); recSurface = rr.start(W, H, hs ? 240 : FPS); outs.add(recSurface); }
            catch (Exception re) { rr = null; recSurface = null; toast("원본 녹화기 준비 실패: " + re.getMessage()); }
            CameraCaptureSession.StateCallback cb = new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) { camSession = s; applyCapture(); }
                @Override public void onConfigureFailed(CameraCaptureSession s) {
                    status(hs ? "240fps 고속 설정 실패 · 60fps로 돌아갑니다" : "카메라 설정 실패", true);
                    if (hs) ui.post(() -> { hs = false; prefs.edit().putBoolean("hs", false).apply(); updSpeedBtn(); restartSession(); });
                }
            };
            if (hs) cam.createConstrainedHighSpeedCaptureSession(outs, cb, camH);
            else cam.createCaptureSession(outs, cb, camH);
        } catch (Exception e) { status("카메라 설정 오류: " + e.getMessage(), true); }
    }

    private void restartSession() {
        if (cam == null || camH == null) return;
        camH.post(() -> {
            try { if (camSession != null) { camSession.stopRepeating(); camSession.close(); } } catch (Exception ignore) {}
            camSession = null;
            if (rr != null) { rr.stop(); rr = null; }
            createSession();
        });
    }

    /** 최근 6초 폰 원본을 갤러리(동영상/SwingCam)에 저장하고 아이패드에 알림 */
    private void saveClip(String why, long preUs) {
        if (rr == null) { toast("원본 녹화기가 없습니다"); return; }
        long now = System.currentTimeMillis();
        if (!"수동".equals(why) && now - lastSaveAt < 6000) return;   // 소리·아이패드 신호가 겹치면 한 번만
        lastSaveAt = now;
        final RingRecorder r = rr; final int f = r.fps;
        saveBtn.setEnabled(false); saveBtn.setText("저장 중…");
        new Thread(() -> {
            File tmp = new File(getCacheDir(), "clip.mp4"); if (tmp.exists()) tmp.delete();
            final long endAt = System.currentTimeMillis();
            int n = r.save(preUs, tmp, videoRot());
            String name = null;
            if (n > 0) {
                String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(new java.util.Date());
                name = "swing_" + ts + "_" + f + "fps.mp4";
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                    cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SwingCam");
                    Uri u = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                    try (InputStream in = new FileInputStream(tmp); OutputStream o = getContentResolver().openOutputStream(u)) {
                        byte[] buf = new byte[1 << 16]; int k; while ((k = in.read(buf)) > 0) o.write(buf, 0, k);
                    }
                } catch (Exception e) { name = null; }
            }
            final String nm = name; final int nn = n;
            ui.post(() -> {
                saveBtn.setEnabled(true); saveBtn.setText("지금 저장 (12초)");
                if (nm != null) { toast("원본 저장: 동영상/SwingCam/" + nm + " (" + nn + "장)");
                    try { sendData(new JSONObject().put("t", "saved").put("name", nm).put("fps", f).put("frames", nn).put("why", why)); } catch (Exception ignore) {}
                    sendClip(tmp, nm, f, !"수동".equals(why), endAt); }
                else toast("원본 저장 실패");
            });
        }).start();
    }


    // ---------- 화면 움직임 측정 (공 소리 오인 방지) ----------
    // 화면 가운데 세로 60% 영역의 밝기 변화량을 0.066초마다 기록. 최근 2초 기록을 보관.
    private byte[] motPrev = null; private final float[] motHist = new float[40]; private final long[] motTime = new long[40]; private int motIdx = 0;
    private void measureMotion(VideoFrame frame) {
        VideoFrame.I420Buffer b = null;
        try {
            VideoFrame.Buffer sc = frame.getBuffer().cropAndScale(0, 0, frame.getBuffer().getWidth(), frame.getBuffer().getHeight(), 96, 54);
            b = sc.toI420(); sc.release();
            int w = b.getWidth(), h = b.getHeight(), st = b.getStrideY(); java.nio.ByteBuffer y = b.getDataY();
            byte[] cur = new byte[w * h];
            for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) cur[r * w + c] = y.get(r * st + c);
            float m = 0;
            if (motPrev != null && motPrev.length == cur.length) {
                // 센서 기준 가로 영상: 가운데 영역(가장자리 20% 제외)만 — 옆 타석 사람은 보통 화면 가장자리
                int x0 = w / 5, x1 = w - w / 5, y0 = h / 5, y1 = h - h / 5; long sum = 0; int n = 0;
                for (int r = y0; r < y1; r++) for (int c = x0; c < x1; c++) { int d = (cur[r * w + c] & 255) - (motPrev[r * w + c] & 255); if (d > 25 || d < -25) sum++; n++; }
                m = n > 0 ? (float) sum / n : 0;
            }
            motPrev = cur;
            synchronized (motHist) { motHist[motIdx] = m; motTime[motIdx] = System.currentTimeMillis(); motIdx = (motIdx + 1) % motHist.length; }
        } catch (Exception ignore) {
        } finally { if (b != null) b.release(); }
    }
    // ---------- 스윙 동작 감지 (폰 자체 판단 · 아이패드 화면 인식에 기대지 않음) ----------
    // 초당 약 15번 작은 화면에서 뼈대를 찾아, 손이 어깨 위로 올라갔다가 0.7초 안에 골반 쪽으로 내려오면 스윙으로 보고 저장.
    private long lastWatchNs = 0; private volatile boolean watchBusy = false; private volatile String watchTxt = "골퍼 찾는 중";
    private long wTopAt = 0, wFired = 0; private volatile long wHighAt = 0, wSeenAt = 0, lastHitSave = 0;
    private void watch(VideoFrame frame) {
        VideoFrame.Buffer nb = null, sc = null; VideoFrame.I420Buffer b = null;
        try {
            nb = SwingFrameUtil.undoRotation(frame.getBuffer(), -sensorOrientation);
            int bw = nb.getWidth(), bh = nb.getHeight(); final int sw = bw >= bh ? 480 : 270, sh = bw >= bh ? 270 : 480;
            sc = nb.cropAndScale(0, 0, bw, bh, sw, sh); b = sc.toI420();
            final int rot = videoRot();
            final int[] px = Analyzer.i420ToArgb(b.getDataY(), b.getStrideY(), b.getDataU(), b.getStrideU(), b.getDataV(), b.getStrideV(), sw, sh, rot);
            final int W2 = rot % 180 == 0 ? sw : sh, H2 = rot % 180 == 0 ? sh : sw; final long t = System.currentTimeMillis();
            watchBusy = true; wW = W2; wH = H2;
            Analyzer.EX.execute(() -> { try { onWatch(Analyzer.livePose(getApplicationContext(), px, W2, H2), t); } catch (Throwable e) { watchTxt = "골퍼 인식 오류"; } finally { watchBusy = false; } });
        } catch (Throwable e) { watchBusy = false;
        } finally { if (b != null) b.release(); if (sc != null) sc.release(); if (nb != null) nb.release(); }
    }
    private volatile long impactAt = 0; private final double[][] boxHist = new double[45][]; private int boxIdx = 0; private volatile int wW = 270, wH = 480;
    /** 최근 6초 동안 실시간 감시가 본 골퍼 위치의 중앙값 [골반x, 골반y, 키(발목-코)] (화면 비율), 5장 미만이면 null */
    private double[] liveBox() {
        long now = System.currentTimeMillis(); java.util.ArrayList<double[]> v = new java.util.ArrayList<>();
        synchronized (boxHist) { for (double[] e : boxHist) if (e != null && now - e[0] < 6000) v.add(e); }
        if (v.size() < 5) return null; double[] o = new double[3];
        for (int k = 0; k < 3; k++) { final int kk = k + 1; double[] a = new double[v.size()]; for (int i = 0; i < a.length; i++) a[i] = v.get(i)[kk]; java.util.Arrays.sort(a); o[k] = a[a.length >> 1]; }
        return o[2] > 0.05 ? o : null;
    }
    private String refKey(double r) { String v = r >= 0.5 ? "face" : r < 0.3 ? "dtl" : null; return v == null ? null : "ref_" + (wide ? "w" : "n") + "_" + v; }
    /** 어드레스처럼 손이 낮고 가만히 있을 때의 촬영 상태를 모아(최근 약 1.5초 중앙값) 기준과 비교해 안내 문구를 만든다 */
    private void setupGuide(double[] p, double tl, double hipX, double hipY, double h, long t) {
        if (h > 0.45) return;   // 손이 올라가 있으면(스윙 중) 판단하지 않는다
        double[] cur = {tl / wH, hipX / wW, hipY / wH, Math.abs(p[2] - p[4]) / tl};
        java.util.ArrayList<double[]> v = new java.util.ArrayList<>();
        synchronized (setupHist) { setupHist[setupIdx] = new double[]{t, cur[0], cur[1], cur[2], cur[3]}; setupIdx = (setupIdx + 1) % setupHist.length; for (double[] e : setupHist) if (e != null && t - e[0] < 1800) v.add(e); }
        if (v.size() < 8) return;
        double[] m = new double[4]; for (int k = 0; k < 4; k++) { double[] a = new double[v.size()]; for (int i = 0; i < a.length; i++) a[i] = v.get(i)[k + 1]; java.util.Arrays.sort(a); m[k] = a[a.length >> 1]; }
        setupNow = m; setupAt = t;
        String key = refKey(m[3]); String txt; int col;
        if (key == null) { txt = "비스듬한 방향입니다 · 폰을 몸 정면이나 타깃 반대쪽 정후방에 두세요"; col = Color.rgb(255, 138, 101); }
        else { String sv = prefs.getString(key, null); String vn = key.endsWith("face") ? "정면" : "후면";
            if (sv == null) { txt = vn + " 촬영 기준 없음 · 자리를 잡고 아래 버튼으로 저장"; col = Color.rgb(143, 163, 154); }
            else { String[] q = sv.split(","); double r0 = Double.parseDouble(q[0]), x0 = Double.parseDouble(q[1]), y0 = Double.parseDouble(q[2]), d0 = Double.parseDouble(q[3]);
                java.util.ArrayList<String> w = new java.util.ArrayList<>(); double sz = m[0] / r0 - 1;
                if (sz > 0.10) w.add("폰을 더 멀리 (몸이 " + Math.round(sz * 100) + "% 크게 찍힘)"); else if (sz < -0.10) w.add("폰을 더 가까이 (몸이 " + Math.round(-sz * 100) + "% 작게 찍힘)");
                if (m[1] - x0 > 0.07) w.add("몸이 기준보다 화면 오른쪽"); else if (m[1] - x0 < -0.07) w.add("몸이 기준보다 화면 왼쪽");
                if (m[2] - y0 > 0.07) w.add("몸이 기준보다 화면 아래쪽"); else if (m[2] - y0 < -0.07) w.add("몸이 기준보다 화면 위쪽");
                if (Math.abs(m[3] - d0) > 0.12) w.add("폰 방향이 기준과 다름 (어깨너비 " + String.format("%.2f → %.2f", d0, m[3]) + ")");
                if (w.isEmpty()) { txt = "✔ " + vn + " 촬영 조건 일치"; col = Color.rgb(88, 214, 141); } else { txt = vn + " · " + android.text.TextUtils.join(" · ", w); col = Color.rgb(255, 196, 77); } } }
        final String ft = txt; final int fc = col; ui.post(() -> { guideTv.setText(ft); guideTv.setTextColor(fc); });
    }
    private void onWatch(double[] p, long t) {
        if (p == null) { watchTxt = "골퍼 안 보임"; return; }
        double shX = (p[2] + p[4]) / 2, shY = (p[3] + p[5]) / 2, hipX = (p[14] + p[16]) / 2, hipY = (p[15] + p[17]) / 2, hy = (p[7] + p[9] + p[11] + p[13]) / 4;
        double tl = Math.hypot(shX - hipX, shY - hipY); if (tl < 6) { watchTxt = "골퍼가 너무 작음"; return; }
        double h = (hipY - hy) / tl;   // 손 높이: 0=골반, 1=어깨
        watchTxt = "골퍼 인식됨"; wSeenAt = t; if (h > 1.0) wHighAt = t;
        try { setupGuide(p, tl, hipX, hipY, h, t); } catch (Throwable ignore) {}
        synchronized (boxHist) { boxHist[boxIdx] = new double[]{t, hipX / wW, hipY / wH, ((p[19] + p[21]) / 2 - p[1]) / wH}; boxIdx = (boxIdx + 1) % boxHist.length; }
        if (h > 1.0) wTopAt = t;
        else if (autoMode == 2 && h < 0.6 && wTopAt > 0 && t - wTopAt < 700 && t - wFired > 6000 && t - lastHitSave > 6000) {   // 동작만으로 저장하는 것은 '빈 스윙도 포함' 모드에서만
            wFired = t; wTopAt = 0; impactAt = t;
            ui.post(() -> toast("스윙 동작 감지 · 저장합니다"));
            ui.postDelayed(() -> saveClip("스윙", 7_000_000L), 1300);
        }
    }

    /** 최근 ms 동안 화면 가운데에서 가장 크게 바뀐 비율(0~1). 내 스윙이면 다운스윙 때 크게 튄다. */
    private float recentMotion(long ms) {
        long now = System.currentTimeMillis(); float mx = 0;
        synchronized (motHist) { for (int i = 0; i < motHist.length; i++) if (now - motTime[i] <= ms && motHist[i] > mx) mx = motHist[i]; }
        return mx;
    }

    /** 마이크로 공 맞는 소리(짧고 큰 충격음)를 감지 → 1.5초 뒤 최근 7초 저장. 아이패드 없이도 동작. */
    private void startMic() {
        if (mic != null || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        micRun = true;
        mic = new Thread(() -> {
            final int SR = 16000, N = 160;   // 10ms 단위
            int min = android.media.AudioRecord.getMinBufferSize(SR, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
            android.media.AudioRecord ar;
            try { ar = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.UNPROCESSED, SR, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR)); }
            catch (Exception e) { return; }
            if (ar.getState() != android.media.AudioRecord.STATE_INITIALIZED) {
                try { ar.release(); ar = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, SR, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR)); } catch (Exception e) { return; }
            }
            short[] b = new short[N]; double bg = 300, prevRms = 0; long lastHit = 0, pendAt = 0; int pendPeak = 0;
            try { ar.startRecording(); } catch (Exception e) { ar.release(); return; }
            while (micRun) {
                int k = ar.read(b, 0, N); if (k <= 0) continue;
                double sum = 0; int peak = 0;
                for (int i = 0; i < k; i++) { int a = Math.abs(b[i]); sum += (double) a * a; if (a > peak) peak = a; }
                double rms = Math.sqrt(sum / k);
                long now = System.currentTimeMillis();
                /* 스크린골프: 공이 맞는 소리 뒤 0.05~0.5초 안에 공이 스크린에 맞는 두 번째 소리가 난다. 빈 스윙(매트 스치는 소리)은 한 번뿐.
                   첫 소리 뒤 이 창 안에서 '새로 솟는' 큰 소리가 오면 저장, 안 오면 빈 스윙으로 보고 버린다. */
                if (pendAt > 0) {
                    long dt = now - pendAt;
                    if (dt >= 50 && peak > 6000 && rms > bg * 4 && rms > prevRms * 2) {
                        final long at = pendAt, gap = dt; final int p1 = pendPeak, p2 = peak; pendAt = 0;
                        if (now - lastHitSave > 5000) { lastHitSave = now; impactAt = at;
                            status("소리 두 번(" + gap + "ms 간격, 세기 " + p1 + "→" + p2 + ") · 공으로 보고 저장", false);
                            ui.post(() -> toast("공 + 스크린 소리 감지 · 저장합니다")); ui.postDelayed(() -> saveClip("소리", 7_000_000L), 1100); }
                    } else if (dt > 500) { final int p1 = pendPeak; pendAt = 0;
                        status("소리 한 번뿐(세기 " + p1 + ") · 빈 스윙으로 보고 저장 안 함", false); ui.post(() -> toast("빈 스윙으로 보고 저장 안 함")); }
                }
                // 충격음: 최대값이 크고(전체의 약 35% 이상) 주변 소음보다 훨씬 큼
                if (autoOn && pendAt == 0 && peak > 11000 && rms > bg * 6 && now - lastHit > 400) {
                    lastHit = now;   // (옆 타석 소리 직후 내 공 소리를 놓치지 않게, 거절한 소리는 0.4초만 막는다)
                    // 내 스윙의 소리인지: 폰이 골퍼를 보고 있으면 '방금(1초 안에) 손이 어깨 위에 있었는가(백스윙 탑)'로, 못 보고 있으면 화면 가운데 움직임으로 판단
                    final boolean poseOk = now - wSeenAt < 2500;
                    final boolean mine = poseOk ? (wHighAt > 0 && now - wHighAt < 1000) : recentMotion(1500) >= 0.02f;
                    final int pk = peak; final double ratio = rms / bg;
                    if (!mine) { ui.post(() -> toast("소리 감지 · 이 화면의 스윙이 아니라 저장 안 함")); status("소리(세기 " + pk + ", 배경의 " + Math.round(ratio) + "배) · 손이 안 올라가 있어 다른 사람 소리로 봄", false); }
                    else if (autoMode == 3) { pendAt = now; pendPeak = peak; }
                    else if (now - lastHitSave > 5000) {
                        lastHitSave = now; impactAt = now;
                        ui.post(() -> toast("공 맞는 소리 감지 · 저장합니다"));
                        ui.postDelayed(() -> saveClip("소리", 7_000_000L), 1500);
                    }
                }
                bg = bg * 0.995 + Math.min(rms, bg * 3) * 0.005;   // 주변 소음(충격음은 거의 반영 안 함)
                prevRms = rms;
            }
            try { ar.stop(); } catch (Exception ignore) {}
            ar.release();
        });
        mic.start();
    }

    /** 저장한 원본을 아이패드로 전송 (데이터 채널, base64 조각). 아이패드가 직접 고속 분석한다. */
    private volatile int clipSeq = 0;
    /** 화면 쪽(아이패드·맥북)이 "분석: 이 기기"로 정하면 false: 폰은 분석하지 않고 원본만 보낸다 */
    private volatile boolean phoneAn = true;
    /** 줄 서 있거나 돌고 있는 폰 분석 수. 0이 아닐 때는 촬영 기준 안내용 골퍼 인식을 쉰다(같은 분석 줄을 쓰기 때문에 분석이 밀린다). */
    private final java.util.concurrent.atomic.AtomicInteger anPending = new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean sending = false;
    private void sendClip(File src, String name, int fps, boolean trim, long srcEndAt) {
        if (dc == null || dc.state() != DataChannel.State.OPEN) return;
        final int id = ++clipSeq;
        new Thread(() -> {
            final File f = new File(getCacheDir(), "send_" + id + ".mp4");
            java.util.concurrent.Future<?> an = null;
            final long[] dl = {Long.MAX_VALUE};   // 이 시각이 지나면 아이패드가 이미 직접 분석을 시작했으므로 폰 분석을 그만둔다
            try {
                // 자동 저장이면 스윙 구간(최근 5초)만 따로 묶어 보냄 → 전송량 약 30% 감소. 수동 저장은 전체.
                int made = 0;
                long endAt = System.currentTimeMillis();
                // 갤러리 저장에 걸린 시간만큼 뒤로 밀려 있으므로 그만큼 더 길게 잘라, 어드레스부터 들어가게 한다(느린 백스윙이 잘리던 문제)
                final long late = Math.max(0, Math.min(3000, endAt - srcEndAt));
                if (trim && rr != null) { try { made = rr.save(5_600_000L + late * 1000L, f, videoRot()); } catch (Exception e) { made = 0; } }
                if (made <= 0) endAt = srcEndAt;
                final long ago = (impactAt > 0 && endAt - impactAt > 0 && endAt - impactAt < 4500) ? endAt - impactAt : -1; final double[] box = liveBox();
                if (made <= 0) try (InputStream in = new FileInputStream(src); OutputStream o = new java.io.FileOutputStream(f)) {
                    byte[] b = new byte[1 << 16]; int k; while ((k = in.read(b)) > 0) o.write(b, 0, k); }
                sending = true;   // 전송 중에는 실시간 화면 전송을 쉬어 와이파이를 원본 전송에 몰아줌
                long size = f.length(); final int CH = 12 * 1024; /* base64 후 약 16KB: 데이터 채널 메시지 한도(64KB)보다 충분히 작게 */ int n = (int) ((size + CH - 1) / CH);
                // 폰에서 바로 분석(전송과 동시에). 측정값만 아이패드로 보내고, 실패하면 아이패드가 대신 분석한다.
                sendData(new JSONObject().put("t", "clipstart").put("id", id).put("name", name).put("size", size).put("n", n).put("fps", fps).put("det", phoneAn ? 1 : 0));
                if (phoneAn) { anPending.incrementAndGet();
                an = Analyzer.EX.submit(() -> { try { analyzeAndSend(f, id, ago, box, dl); } finally { anPending.decrementAndGet(); } }); }
                byte[] b = new byte[CH];
                try (InputStream in = new FileInputStream(f)) {
                    for (int i = 0; i < n; i++) {
                        int got = 0, k; while (got < CH && (k = in.read(b, got, CH - got)) > 0) got += k;
                        String d = android.util.Base64.encodeToString(b, 0, got, android.util.Base64.NO_WRAP);
                        while (dc != null && dc.state() == DataChannel.State.OPEN && dc.bufferedAmount() > 2L * 1024 * 1024) Thread.sleep(2);
                        if (dc == null || dc.state() != DataChannel.State.OPEN || id != clipSeq) return;
                        sendData(new JSONObject().put("t", "clip").put("id", id).put("i", i).put("d", d));
                    }
                }
                sendData(new JSONObject().put("t", "clipend").put("id", id));
                dl[0] = System.currentTimeMillis() + 28_000;   // 아이패드는 원본을 다 받은 뒤 30초까지만 폰 분석을 기다린다
            } catch (Exception e) { ui.post(() -> toast("아이패드 전송 실패: " + e.getMessage())); }
            finally { sending = false;
                if (an != null) try { an.get(60, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignore) {}   // 분석이 파일을 다 읽은 뒤 지움
                f.delete(); }
        }).start();
    }

    /** 폰 안 분석 → 측정값(JSON)을 12KB씩 나눠 아이패드로 */
    private void analyzeAndSend(File f, int id, long ago, double[] box, long[] dl) {
        /* 새 스윙이 들어왔거나(이 분석 결과는 아무도 안 쓴다) 아이패드가 기다리다 직접 분석을 시작한 뒤에는 그만둔다.
           예전에는 끝까지 돌려서, 스윙이 이어지면 분석이 줄줄이 밀리고 폰이 과열됐다. */
        final java.util.function.BooleanSupplier stale = () -> id != clipSeq || System.currentTimeMillis() > dl[0];
        if (stale.getAsBoolean()) { status("이전 스윙 분석 건너뜀", false); return; }
        try {
            Analyzer.Result r = Analyzer.run(getApplicationContext(), f, line -> { if (stale.getAsBoolean()) throw new java.util.concurrent.CancellationException("stale"); status(line, false); }, ago, box);
            if (stale.getAsBoolean()) { status("이전 스윙 분석 건너뜀", false); return; }
            String s = r.json; final int CH = 12000; int n = (s.length() + CH - 1) / CH;
            for (int i = 0; i < n; i++) sendData(new JSONObject().put("t", "det").put("id", id).put("i", i).put("n", n).put("d", s.substring(i * CH, Math.min(s.length(), (i + 1) * CH))));
            status(r.summary, false);
        } catch (Throwable e) {
            if (stale.getAsBoolean()) { status(id != clipSeq ? "이전 스윙 분석 중단(새 스윙 우선)" : "폰 분석이 늦어 중단 · 아이패드가 분석합니다", false); return; }
            String m = String.valueOf(e.getMessage() != null ? e.getMessage() : e);
            try { sendData(new JSONObject().put("t", "det").put("id", id).put("err", m)); } catch (Exception ignore) {}
            status("폰 분석 실패: " + m + " · 아이패드가 대신 분석합니다", true);
        }
    }

    /** 셔터 적용. 수동일 때 ISO는 '자동일 때의 밝기'를 유지하도록 계산(셔터가 짧아진 만큼 ISO를 올림, 최대치 제한) */
    private void applyCapture() {
        if (camSession == null || cam == null) return;
        camH.post(() -> {
            try {
                CaptureRequest.Builder rb = cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                rb.addTarget(camSurface);
                if (recSurface != null) rb.addTarget(recSurface);
                int tf = hs ? 240 : FPS;
                rb.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(tf, tf));
                rb.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                long s = SHUTTERS[shutterIdx];
                if (s > 0) {
                    long exp = 1_000_000_000L / s;
                    int iso = 1600;
                    if (autoExp > 0 && autoIso > 0) iso = (int) Math.round(autoIso * (double) autoExp / exp);
                    iso = Math.max(isoRange.getLower(), Math.min(isoRange.getUpper(), iso));
                    rb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                    rb.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp);
                    rb.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
                }
                CameraCaptureSession.CaptureCallback ccb = new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession ss, CaptureRequest r, TotalCaptureResult res) {
                        Long e = res.get(CaptureResult.SENSOR_EXPOSURE_TIME); Integer i = res.get(CaptureResult.SENSOR_SENSITIVITY);
                        if (e != null) curExp = e; if (i != null) curIso = i;
                        if (SHUTTERS[shutterIdx] == 0 && e != null && i != null) { autoExp = e; autoIso = i; }
                    }
                };
                if (hs && camSession instanceof CameraConstrainedHighSpeedCaptureSession) {
                    CameraConstrainedHighSpeedCaptureSession h = (CameraConstrainedHighSpeedCaptureSession) camSession;
                    h.setRepeatingBurst(h.createHighSpeedRequestList(rb.build()), ccb, camH);
                } else camSession.setRepeatingRequest(rb.build(), ccb, camH);
            } catch (Exception e) { status("셔터 적용 실패: " + e.getMessage(), true); }
        });
    }

    // ---------- 기울기 (cam.html 과 같은 계산) ----------
    private void startTilt() {
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        Sensor a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (a == null) return;
        sm.registerListener(new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) {
                float k = gravN < 10 ? 0.5f : 0.1f;
                for (int i = 0; i < 3; i++) grav[i] += k * (e.values[i] - grav[i]);
                gravN++;
                double gx = grav[0], gy = grav[1], sz = grav[2];
                // 폰 방향(세로/가로) 판정: OrientationEventListener 와 같은 기준 (0=세로, 90=시계방향으로 눕힘)
                double ax = Math.abs(gx), ay = Math.abs(gy);
                if (ax > ay * 1.4) devRot = gx < 0 ? 90 : 270; else if (ay > ax * 1.4) devRot = gy < 0 ? 180 : 0;
                double ux = devRot == 90 ? -1 : devRot == 270 ? 1 : 0, uy = devRot == 0 ? 1 : devRot == 180 ? -1 : 0;
                double sy = gx * ux + gy * uy, sx = gx * uy - gy * ux;   // 화면 위쪽/오른쪽 기준 중력
                if (sy < 0) { sx = -sx; sy = -sy; sz = -sz; }
                double r = Math.toDegrees(Math.atan2(-sx, sy)), up = Math.toDegrees(Math.atan2(sz, Math.hypot(sx, sy)));
                pitch = -up; roll = r;   // 후면 카메라 기준 (cam.html 과 동일)
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        }, a, SensorManager.SENSOR_DELAY_GAME);
    }

    // ---------- 주기 작업: 기울기·생존 신호 전송, 화면 표시 ----------
    private long hbT = 0, infoT = 0;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long now = System.currentTimeMillis();
            if (pitch != null) {
                boolean bad = Math.abs(pitch) > 10 || Math.abs(roll) > 3;
                levelTv.setText((devRot % 180 != 0 ? "가로 · " : "세로 · ") + (pitch > 0 ? "위로 " : "아래로 ") + Math.abs(Math.round(pitch)) + "° · 좌우 " + Math.round(Math.abs(roll)) + "° " + (bad ? "기울어짐" : "수평"));
                levelTv.setTextColor(bad ? Color.rgb(255, 138, 101) : Color.rgb(88, 214, 141));
            }
            infoTv.setText(String.format("%dx%d · 원본 녹화 %.0ffps · 화면 %.0ffps · 셔터 %s · ISO %d", W, H, recFps, camFps,
                    curExp > 0 ? "1/" + Math.round(1e9 / curExp) : "?", curIso) + " · " + watchTxt);
            if (dc != null && dc.state() == DataChannel.State.OPEN) {
                try {
                    if (pitch != null) sendData(new JSONObject().put("t", "tilt").put("pitch", pitch).put("roll", roll));
                    else if (now - hbT > 1000) { hbT = now; sendData(new JSONObject().put("t", "hb")); }
                    if (now - infoT > 3000) { infoT = now; sendInfo(); }
                } catch (Exception ignore) {}
            }
            ui.postDelayed(this, 100);
        }
    };

    private void sendInfo() {
        try {
            long s = SHUTTERS[shutterIdx];
            sendData(new JSONObject().put("t", "info").put("label", "스윙 카메라 앱 · 셔터 " + (s == 0 ? "자동" : "1/" + s) + " · 원본 " + (hs ? 240 : FPS) + "fps")
                    .put("w", H).put("h", W).put("fps", camFps > 1 ? Math.min(60, camFps) : FPS).put("zoom", 1).put("zx", 0.5).put("zy", 0.5).put("hw", false));
        } catch (Exception ignore) {}
    }

    /** PeerJS 'json' 직렬화와 같은 형식: JSON 문자열을 UTF-8 바이트로 */
    private void sendData(JSONObject o) {
        if (dc == null || dc.state() != DataChannel.State.OPEN) return;
        byte[] b = o.toString().getBytes(StandardCharsets.UTF_8);
        dc.send(new DataChannel.Buffer(ByteBuffer.wrap(b), true));
    }

    // ---------- 신호(PeerJS) ----------
    private int sigFails = 0;
    private void restartSignal() {
        closeRemote();
        if (pj != null) pj.close();
        status("중개 서버 접속 중…", false);
        pj = new PeerJs(PFX + code, new PeerJs.Listener() {
            @Override public void onOpen() { sigFails = 0; status("아이패드 연결 기다리는 중 · 위 번호를 아이패드에 입력하세요", false); }
            @Override public void onMessage(String type, String src, JSONObject p) { onSignal(type, src, p); }
            @Override public void onClosed(String why) {
                // 실패할수록 천천히 다시 시도(3초→6→12…최대 60초). 3초마다 계속 두드리면 서버가 이 인터넷 주소 전체를 막는다(429).
                final boolean limited = why.contains("429");
                sigFails++;
                final int wait = limited ? 60 : (int) Math.min(60, 3 * Math.pow(2, Math.min(5, sigFails - 1)));
                if (why.startsWith("ID-TAKEN")) status("번호가 이미 쓰이는 중 · " + wait + "초 뒤 다시 시도", true);
                else if (limited) status("중개 서버가 접속을 잠시 제한함(요청 과다) · " + wait + "초 뒤 다시 시도. 급하면 와이파이를 끄고 LTE로", true);
                else status("중개 서버 연결 끊김 · " + wait + "초 뒤 다시 접속 (" + why + ")", true);
                final PeerJs me = pj;
                ui.postDelayed(() -> { if (pj == me && pj != null && !pj.isOpen()) pj.connect(); }, wait * 1000L);
            }
        });
        pj.connect();
    }

    private PeerConnection.RTCConfiguration rtcConfig() {
        List<PeerConnection.IceServer> s = new ArrayList<>();
        s.add(PeerConnection.IceServer.builder(Arrays.asList("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")).createIceServer());
        s.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer());
        s.add(PeerConnection.IceServer.builder(Arrays.asList("turn:eu-0.turn.peerjs.com:3478", "turn:us-0.turn.peerjs.com:3478"))
                .setUsername("peerjs").setPassword("peerjsp").createIceServer());
        PeerConnection.RTCConfiguration c = new PeerConnection.RTCConfiguration(s);
        c.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        c.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        return c;
    }

    private void onSignal(String type, String src, JSONObject p) {
        try {
            String cid = p.optString("connectionId");
            switch (type) {
                case "OFFER":
                    if ("data".equals(p.optString("type"))) acceptData(src, cid, p.getJSONObject("sdp").getString("sdp"));
                    break;
                case "ANSWER":
                    if (cid.equals(mediaId) && mediaPc != null)
                        mediaPc.setRemoteDescription(new Sdp("미디어 응답") { @Override public void onSetSuccess() { mediaRemoteSet = true; flush(mediaPc, pendMedia); } },
                                new SessionDescription(SessionDescription.Type.ANSWER, p.getJSONObject("sdp").getString("sdp")));
                    break;
                case "CANDIDATE": {
                    JSONObject c = p.getJSONObject("candidate");
                    IceCandidate ic = new IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), c.getString("candidate"));
                    if (cid.equals(dataId) && dataPc != null) { sigIn++; pathStatus(); if (dataRemoteSet) dataPc.addIceCandidate(ic); else pendData.add(ic); }
                    else if (cid.equals(mediaId) && mediaPc != null) { if (mediaRemoteSet) mediaPc.addIceCandidate(ic); else pendMedia.add(ic); }
                    break;
                }
                case "LEAVE": case "EXPIRE":
                    if (src != null && src.equals(remote)) { closeRemote(); status("아이패드 연결 끊김 · 다시 기다리는 중", true); }
                    break;
            }
        } catch (Exception e) { status("신호 처리 오류: " + e.getMessage(), true); }
    }

    private void flush(PeerConnection pc, List<IceCandidate> q) { for (IceCandidate c : q) pc.addIceCandidate(c); q.clear(); }

    /** 아이패드가 데이터 연결을 요청함 → 응답하고, 열리면 영상 전화를 검 */
    private void acceptData(String src, String cid, String sdp) {
        closeRemote();
        remote = src; dataId = cid; dataRemoteSet = false; pendData.clear();
        sigOut = 0; sigIn = 0; ansSent = false; pathUp = false; pathStatus();
        dataPc = factory.createPeerConnection(rtcConfig(), new PcObs("data", cid) {
            @Override public void onDataChannel(DataChannel ch) {
                dc = ch;
                ch.registerObserver(new DataChannel.Observer() {
                    @Override public void onBufferedAmountChange(long l) {}
                    @Override public void onStateChange() { if (ch.state() == DataChannel.State.OPEN) ui.post(() -> onDataOpen()); }
                    @Override public void onMessage(DataChannel.Buffer buf) {
                        try { byte[] b = new byte[buf.data.remaining()]; buf.data.get(b); JSONObject m = new JSONObject(new String(b, StandardCharsets.UTF_8));
                            if ("an".equals(m.optString("t"))) { phoneAn = m.optBoolean("phone", true); status(phoneAn ? "분석: 폰에서" : "분석: 화면 쪽 기기에서 (폰은 원본만 보냄)", false); }
                            else if ("lens".equals(m.optString("t"))) toast("렌즈 바꾸기는 아직 지원하지 않습니다");
                            else if ("swing".equals(m.optString("t"))) { if (autoMode == 2) ui.postDelayed(() -> saveClip("스윙", 7_000_000L), 1200); }   // '공을 칠 때만' 모드에서는 아이패드의 동작 감지로 저장하지 않음(빈 스윙 제외)   // 피니시 뒤 조금 더 담고 저장
                        } catch (Exception ignore) {}
                    }
                });
            }
        });
        if (dataPc == null) { status("연결 생성 실패", true); return; }
        dataPc.setRemoteDescription(new Sdp("데이터 요청") {
            @Override public void onSetSuccess() {
                dataRemoteSet = true; flush(dataPc, pendData);
                dataPc.createAnswer(new Sdp("데이터 응답 만들기") {
                    @Override public void onCreateSuccess(SessionDescription d) {
                        dataPc.setLocalDescription(new Sdp("데이터 응답 적용"), d);
                        try {
                            pj.send("ANSWER", remote, new JSONObject()
                                    .put("sdp", new JSONObject().put("type", "answer").put("sdp", d.description))
                                    .put("type", "data").put("connectionId", cid).put("browser", "chrome"));
                            ansSent = true; pathStatus();
                        } catch (Exception e) { status("응답 보내기 실패: " + e.getMessage(), true); }
                    }
                }, new MediaConstraints());
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp));
    }

    private void onDataOpen() {
        pathUp = true; status("아이패드 연결됨 · 영상 보내는 중", false);
        sendInfo();
        if (mediaPc == null) startCall();
    }

    private void startCall() {
        mediaId = "mc_" + Long.toString(new SecureRandom().nextLong() & Long.MAX_VALUE, 36);
        mediaRemoteSet = false; pendMedia.clear();
        final String cid = mediaId;
        mediaPc = factory.createPeerConnection(rtcConfig(), new PcObs("media", cid));
        if (mediaPc == null) return;
        RtpSender sender = mediaPc.addTrack(vtrack, Collections.singletonList("swing"));
        mediaPc.createOffer(new Sdp("영상 요청 만들기") {
            @Override public void onCreateSuccess(SessionDescription d) {
                mediaPc.setLocalDescription(new Sdp("영상 요청 적용") {
                    @Override public void onSetSuccess() {
                        try {   // 화질: 최대 40Mbps, 프레임 수 우선
                            RtpParameters rp = sender.getParameters();
                            for (RtpParameters.Encoding e : rp.encodings) { e.maxBitrateBps = 40_000_000; e.maxFramerate = FPS; }
                            rp.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
                            sender.setParameters(rp);
                        } catch (Exception ignore) {}
                    }
                }, d);
                try {
                    pj.send("OFFER", remote, new JSONObject()
                            .put("sdp", new JSONObject().put("type", "offer").put("sdp", d.description))
                            .put("type", "media").put("connectionId", cid));
                } catch (Exception ignore) {}
            }
        }, new MediaConstraints());
    }

    private void closeRemote() {
        try { if (dc != null) { dc.unregisterObserver(); dc.close(); } } catch (Exception ignore) {}
        try { if (mediaPc != null) mediaPc.close(); } catch (Exception ignore) {}
        try { if (dataPc != null) dataPc.close(); } catch (Exception ignore) {}
        dc = null; mediaPc = null; dataPc = null; mediaId = null; dataId = null; remote = null;
    }

    /* 연결이 어디서 멈췄는지 폰 화면에 보이게: 응답을 보냈는지, 주소 후보를 몇 개 보내고 받았는지 */
    private volatile int sigOut = 0, sigIn = 0; private volatile boolean ansSent = false, pathUp = false;
    private void pathStatus() { if (!pathUp) status("아이패드가 접속함 · 경로 찾는 중 (응답 " + (ansSent ? "보냄" : "준비 중") + " · 내 주소 " + sigOut + "개 보냄 · 상대 주소 " + sigIn + "개 받음)", false); }
    /** 연결 상태 감시 + 경로 후보를 상대에게 전달 */
    private class PcObs implements PeerConnection.Observer {
        final String kind, cid;
        PcObs(String kind, String cid) { this.kind = kind; this.cid = cid; }
        @Override public void onIceCandidate(IceCandidate c) {
            try {
                pj.send("CANDIDATE", remote, new JSONObject()
                        .put("candidate", new JSONObject().put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex))
                        .put("type", kind).put("connectionId", cid));
                if ("data".equals(kind)) { sigOut++; pathStatus(); }
            } catch (Exception ignore) {}
        }
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
            if ("media".equals(kind) && s == PeerConnection.IceConnectionState.CONNECTED) status("아이패드로 영상 보내는 중", false);
            if (s == PeerConnection.IceConnectionState.FAILED) {
                status("경로 연결 실패 · 같은 와이파이인지 확인", true);
                ui.post(() -> { if (cid.equals(dataId) || cid.equals(mediaId)) closeRemote(); });
            }
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState s) {}
        @Override public void onIceConnectionReceivingChange(boolean b) {}
        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) {}
        @Override public void onIceCandidatesRemoved(IceCandidate[] c) {}
        @Override public void onAddStream(MediaStream m) {}
        @Override public void onRemoveStream(MediaStream m) {}
        @Override public void onDataChannel(DataChannel d) {}
        @Override public void onRenegotiationNeeded() {}
        @Override public void onAddTrack(RtpReceiver r, MediaStream[] m) {}
    }

    private class Sdp implements SdpObserver {
        final String what;
        Sdp(String what) { this.what = what; }
        @Override public void onCreateSuccess(SessionDescription d) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String e) { status(what + " 실패: " + e, true); }
        @Override public void onSetFailure(String e) { status(what + " 실패: " + e, true); }
    }

    // ---------- 앱 안 업데이트 ----------
    private int myVersion() { try { return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode(); } catch (Exception e) { return 0; } }
    private void checkUpdate() {
        new Thread(() -> {
            int v;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(REL + "version.txt?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(8000);
                try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) { v = Integer.parseInt(r.readLine().trim()); }
            } catch (Exception e) { v = -1; }
            final int lv = v; latest = v;
            ui.post(() -> {
                int mine = myVersion();
                updBtn.setEnabled(true);
                if (lv > mine) { updBtn.setText("새 버전 있음 (" + mine + " → " + lv + ") · 눌러서 설치"); updBtn.setOnClickListener(x -> startUpdate()); }
                else { updBtn.setText((lv < 0 ? "업데이트 확인 실패" : "최신 버전") + " (" + mine + ") · 다시 확인"); updBtn.setOnClickListener(x -> { updBtn.setText("확인 중…"); checkUpdate(); }); }
            });
        }).start();
    }
    private void startUpdate() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            toast("이 앱의 '출처를 알 수 없는 앱 설치'를 허용한 뒤 다시 누르세요.");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        DownloadManager.Request rq = new DownloadManager.Request(Uri.parse(REL + "swingcam.apk?t=" + System.currentTimeMillis()));
        rq.setTitle("스윙 카메라 업데이트"); rq.setMimeType("application/vnd.android.package-archive");
        rq.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "swingcam-" + latest + ".apk");
        long id = dm.enqueue(rq);
        updBtn.setText("내려받는 중…"); updBtn.setEnabled(false);
        registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent it) {
                if (it.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return;
                try { unregisterReceiver(this); } catch (Exception ignore) {}
                Uri apk = dm.getUriForDownloadedFile(id);
                updBtn.setEnabled(true);
                if (apk == null) { updBtn.setText("내려받기 실패 · 다시 누르기"); return; }
                startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(apk, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
                updBtn.setText("설치 화면에서 '업데이트'를 누르세요");
            }
        }, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED);
    }

    @Override protected void onDestroy() {
        micRun = false;
        super.onDestroy();
        ui.removeCallbacks(tick);
        closeRemote();
        if (pj != null) pj.close();
        try { if (camSession != null) camSession.close(); } catch (Exception ignore) {}
        try { if (cam != null) cam.close(); } catch (Exception ignore) {}
        if (rr != null) rr.stop();
        try { if (sth != null) { sth.stopListening(); sth.dispose(); } } catch (Exception ignore) {}
        try { preview.release(); } catch (Exception ignore) {}
        if (camThread != null) camThread.quitSafely();
    }
}
