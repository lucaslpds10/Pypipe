package com.pypipe.dub;

import android.Manifest;
import android.app.DownloadManager;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends AppCompatActivity {

    private static final String SERVER_URL = "http://127.0.0.1:5057";
    private BackgroundWebView webView;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean pageLoaded = false;
    private boolean inPipMode = false;
    private boolean isLandscape = false;
    private boolean isFullscreen = false;
    private float currentPitch = 1.0f;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                notifyWebViewBackground(true);
            } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())
                    || Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                notifyWebViewBackground(false);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED);

        PlaybackService.setActionListener(action -> runOnUiThread(() -> {
            if (webView != null && pageLoaded) {
                webView.evaluateJavascript("window.onMediaServiceAction && window.onMediaServiceAction('" + action + "');", null);
            }
        }));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0F0F0F"));

        webView = new BackgroundWebView(this);
        webView.setBackgroundColor(Color.parseColor("#0F0F0F"));
        webView.setVisibility(View.INVISIBLE);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(android.webkit.WebView view, String url) {
                super.onPageFinished(view, url);
                pageLoaded = true;
                if (ttsReady) {
                    webView.evaluateJavascript("window.refreshAndroidVoices && window.refreshAndroidVoices();", null);
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        FrameLayout loadingBox = new FrameLayout(this);
        ProgressBar spinner = new ProgressBar(this);
        FrameLayout.LayoutParams spParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        loadingBox.addView(spinner, spParams);

        TextView loadingText = new TextView(this);
        loadingText.setText("Iniciando PyPipe Dub v8...");
        loadingText.setTextColor(Color.parseColor("#FF0033"));
        loadingText.setTextSize(16f);
        FrameLayout.LayoutParams txParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
        );
        txParams.topMargin = 140;
        loadingBox.addView(loadingText, txParams);

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        root.addView(loadingBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        setContentView(root);

        initTts();

        new Thread(() -> {
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(getApplicationContext()));
                }
                Python py = Python.getInstance();
                PyObject serverMod = py.getModule("server");
                serverMod.callAttr("start_server_background", getFilesDir().getAbsolutePath());

                waitForServer();

                runOnUiThread(() -> {
                    loadingBox.setVisibility(View.GONE);
                    webView.setVisibility(View.VISIBLE);
                    webView.loadUrl(SERVER_URL);
                });
            } catch (Exception e) {
                runOnUiThread(() -> loadingText.setText("Erro ao iniciar: " + e.getMessage()));
            }
        }).start();
    }

    private void notifyWebViewBackground(boolean inBg) {
        if (inPipMode) inBg = false;
        final boolean state = inBg;
        if (webView != null && pageLoaded) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.setAppBackground && window.setAppBackground(" + state + ");",
                    null
            ));
        }
    }

    private void updateSystemUiFullscreen(boolean fullscreen) {
        isFullscreen = fullscreen;
        View decor = getWindow().getDecorView();
        if (fullscreen) {
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void startOrUpdateService(String title, String channel, boolean playing, long posMs, long durMs) {
        Intent svc = new Intent(this, PlaybackService.class);
        if (title != null && !title.isEmpty()) svc.putExtra("title", title);
        if (channel != null && !channel.isEmpty()) svc.putExtra("channel", channel);
        svc.putExtra("playing", playing);
        svc.putExtra("posMs", posMs);
        svc.putExtra("durMs", durMs);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
    }

    private void stopPlaybackService() {
        stopService(new Intent(this, PlaybackService.class));
    }

    private void notifySpeechFinished(String utteranceId) {
        if (webView != null && pageLoaded && utteranceId != null) {
            final String safeId = utteranceId.replace("'", "");
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.onAndroidSpeechDone && window.onAndroidSpeechDone('" + safeId + "');",
                    null
            ));
        }
    }

    private void initTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int res = tts.setLanguage(new Locale("pt", "BR"));
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(new Locale("pt"));
                }
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        notifySpeechFinished(utteranceId);
                    }

                    @Override
                    public void onError(String utteranceId) {
                        notifySpeechFinished(utteranceId);
                    }

                    @Override
                    public void onStop(String utteranceId, boolean interrupted) {
                        if (!interrupted) {
                            notifySpeechFinished(utteranceId);
                        }
                    }
                });
                ttsReady = true;
                if (pageLoaded && webView != null) {
                    runOnUiThread(() -> webView.evaluateJavascript("window.refreshAndroidVoices && window.refreshAndroidVoices();", null));
                }
            }
        });
    }

    private void waitForServer() {
        for (int i = 0; i < 40; i++) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(SERVER_URL + "/api/ping").openConnection();
                conn.setConnectTimeout(500);
                conn.setReadTimeout(500);
                if (conn.getResponseCode() == 200) {
                    conn.disconnect();
                    return;
                }
                conn.disconnect();
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        inPipMode = isInPictureInPictureMode;
        if (webView != null && pageLoaded) {
            runOnUiThread(() -> webView.evaluateJavascript(
                    "window.setPipMode && window.setPipMode(" + isInPictureInPictureMode + ");",
                    null
            ));
        }
    }

    @Override
    protected void onUserLeaveHint() {
        if (!inPipMode) {
            notifyWebViewBackground(true);
        }
        super.onUserLeaveHint();
    }

    @Override
    protected void onPause() {
        if (!inPipMode) {
            notifyWebViewBackground(true);
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        notifyWebViewBackground(false);
        if (isFullscreen) {
            updateSystemUiFullscreen(true);
        }
    }

    @Override
    public void onBackPressed() {
        if (isFullscreen) {
            updateSystemUiFullscreen(false);
            if (isLandscape) {
                isLandscape = false;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            }
            if (webView != null && pageLoaded) {
                webView.evaluateJavascript("window.exitFullscreenFromAndroid && window.exitFullscreenFromAndroid();", null);
            }
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            moveTaskToBack(true);
        }
    }

    @Override
    protected void onDestroy() {
        PlaybackService.setActionListener(null);
        try {
            unregisterReceiver(screenReceiver);
        } catch (Exception ignored) {
        }
        stopPlaybackService();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }

    public class AndroidBridge {

        @JavascriptInterface
        public boolean isTtsReady() {
            return ttsReady;
        }

        @JavascriptInterface
        public String getVoicesJson() {
            JSONArray arr = new JSONArray();
            if (!ttsReady || tts == null) return "[]";
            try {
                Set<Voice> voices = tts.getVoices();
                if (voices != null) {
                    int idx = 1;
                    for (Voice v : voices) {
                        Locale loc = v.getLocale();
                        if (loc == null) continue;
                        String lang = loc.getLanguage();
                        if (!"pt".equalsIgnoreCase(lang)) continue;
                        JSONObject o = new JSONObject();
                        o.put("name", v.getName());
                        String country = loc.getCountry();
                        String region = "BR".equalsIgnoreCase(country) ? "Brasil" : ("PT".equalsIgnoreCase(country) ? "Portugal" : country);
                        boolean isLocal = !v.isNetworkConnectionRequired();
                        String quality = isLocal ? "Offline" : "Online";
                        o.put("local", isLocal);
                        o.put("label", "Voz PT-" + region + " #" + idx + " (" + quality + ")");
                        arr.put(o);
                        idx++;
                    }
                }
            } catch (Exception ignored) {
            }
            return arr.toString();
        }

        @JavascriptInterface
        public void setVoice(String voiceName) {
            if (!ttsReady || tts == null || voiceName == null || voiceName.isEmpty()) return;
            runOnUiThread(() -> {
                try {
                    Set<Voice> voices = tts.getVoices();
                    if (voices != null) {
                        for (Voice v : voices) {
                            if (voiceName.equals(v.getName())) {
                                tts.setVoice(v);
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void setPitch(float pitch) {
            currentPitch = Math.max(0.5f, Math.min(2.0f, pitch));
            if (ttsReady && tts != null) {
                runOnUiThread(() -> tts.setPitch(currentPitch));
            }
        }

        @JavascriptInterface
        public void setBackgroundPlayback(boolean active, String title, String channel, boolean playing, long posMs, long durMs) {
            runOnUiThread(() -> {
                if (active) {
                    startOrUpdateService(title, channel, playing, posMs, durMs);
                } else {
                    stopPlaybackService();
                }
            });
        }

        @JavascriptInterface
        public void enterPipMode() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        PictureInPictureParams params = new PictureInPictureParams.Builder()
                                .setAspectRatio(new Rational(16, 9))
                                .build();
                        enterPictureInPictureMode(params);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "PiP indisponível neste aparelho: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                } else {
                    Toast.makeText(MainActivity.this, "Player flutuante requer Android 8 ou superior.", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void setFullscreen(boolean enable) {
            runOnUiThread(() -> updateSystemUiFullscreen(enable));
        }

        @JavascriptInterface
        public void toggleOrientation() {
            runOnUiThread(() -> {
                isLandscape = !isLandscape;
                if (isLandscape) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                }
            });
        }

        @JavascriptInterface
        public void speak(String text, float rate, float volume) {
            speakWithId(text, rate, volume, "pypipe_dub_" + System.currentTimeMillis());
        }

        @JavascriptInterface
        public void speakWithId(String text, float rate, float volume, String uttId) {
            if (!ttsReady || tts == null || text == null || text.trim().isEmpty()) return;
            final String id = (uttId != null && !uttId.isEmpty()) ? uttId : ("pypipe_dub_" + System.currentTimeMillis());
            runOnUiThread(() -> {
                tts.setPitch(currentPitch);
                tts.setSpeechRate(Math.max(0.5f, Math.min(2.6f, rate)));
                Bundle params = new Bundle();
                params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Math.max(0f, Math.min(1f, volume)));
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id);
            });
        }

        @JavascriptInterface
        public void stopSpeech() {
            if (tts != null) {
                runOnUiThread(() -> tts.stop());
            }
        }

        @JavascriptInterface
        public void saveTextFile(String filename, String content) {
            try {
                byte[] bytes = ("\uFEFF" + content).getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentResolver resolver = getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream os = resolver.openOutputStream(uri)) {
                            if (os != null) os.write(bytes);
                        }
                    }
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    File file = new File(dir, filename);
                    try (FileOutputStream fos = new FileOutputStream(file)) {
                        fos.write(bytes);
                    }
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Salvo em Downloads: " + filename, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Erro ao salvar: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }

        @JavascriptInterface
        public void downloadUrl(String url, String filename) {
            try {
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setTitle(filename);
                req.setDescription("Baixando áudio do PyPipe Dub...");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename);
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(req);
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Download iniciado: " + filename, Toast.LENGTH_SHORT).show());
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Erro no download: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }
    }
}
