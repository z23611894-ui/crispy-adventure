package com.nagham.best;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.ContentUris;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.database.Cursor;
import android.media.MediaPlayer;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.MediaMetadata;
import android.os.Handler;
import android.os.Looper;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import android.content.pm.PackageManager;
import androidx.webkit.WebViewAssetLoader;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER_REQUEST = 4107;
    private static final int MEDIA_PERMISSION_REQUEST = 4108;
    private WebViewAssetLoader assetLoader;
    private MediaPlayer nativeMediaPlayer;
    private final Handler nativePlayerHandler = new Handler(Looper.getMainLooper());
    private boolean nativePlayerLooping;
    private boolean nativePlayerMuted;
    private boolean nativePendingPlay;
    private MediaSession mediaSession;
    private static final String NOTIFICATION_CHANNEL_ID = "nagham_playback_channel";
    private static final int NOTIFICATION_ID = 1042;
    private String currentNotifTitle = "نغمة بست";
    private String currentNotifArtist = "مشغل الصوت";
    private long nativeLoadGeneration = 0;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(android.graphics.Color.rgb(8, 11, 17));
        getWindow().setNavigationBarColor(android.graphics.Color.BLACK);
        webView = new WebView(this);
        webView.setBackgroundColor(android.graphics.Color.BLACK);
        setContentView(webView);

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadsImagesAutomatically(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setDefaultTextEncodingName("UTF-8");
        s.setTextZoom(100);
        webView.addJavascriptInterface(new DeviceMediaBridge(), "NaghamMedia");
        webView.addJavascriptInterface(new NativeMediaBridge(), "NaghamMediaPlayer");
        initNativeMediaSession();

        webView.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                // Also sync when permission was already granted before this launch.
                view.evaluateJavascript(
                        "if(window.syncDeviceAudioLibrary)window.syncDeviceAudioLibrary();", null);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                try { startActivityForResult(intent, FILE_CHOOSER_REQUEST); }
                catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    Toast.makeText(MainActivity.this, "تعذر فتح مدير الملفات", Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setMimeType(mimeType);
                req.addRequestHeader("User-Agent", userAgent);
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                        android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType));
                ((DownloadManager)getSystemService(DOWNLOAD_SERVICE)).enqueue(req);
                Toast.makeText(this, "بدأ حفظ الملف في التنزيلات", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show();
            }
        });

        if (state == null) webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
        else webView.restoreState(state);
        // Request permissions only after WebView exists, so the grant callback can sync the library.
        requestMediaPermissions();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) results = new Uri[]{data.getData()};
            }
            if (resultCode == RESULT_OK && data != null) {
                final int takeFlags = data.getFlags()
                        & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                        Uri uri = data.getClipData().getItemAt(i).getUri();
                        persistReadPermission(uri, takeFlags);
                    }
                } else if (data.getData() != null) {
                    persistReadPermission(data.getData(), takeFlags);
                }
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    private void requestMediaPermissions() {
        java.util.ArrayList<String> needed = new java.util.ArrayList<>();

        if (Build.VERSION.SDK_INT >= 33) {
            String audioPermission = "android.permission.READ_MEDIA_AUDIO";
            if (ContextCompat.checkSelfPermission(this, audioPermission)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(audioPermission);
            }
            String notificationPermission = "android.permission.POST_NOTIFICATIONS";
            if (ContextCompat.checkSelfPermission(this, notificationPermission)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(notificationPermission);
            }
        } else {
            String audioPermission = "android.permission.READ_EXTERNAL_STORAGE";
            if (ContextCompat.checkSelfPermission(this, audioPermission)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(audioPermission);
            }
        }

        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(
                    this, needed.toArray(new String[0]), MEDIA_PERMISSION_REQUEST);
        } else {
            syncDeviceAudioLibraryInWebView();
        }
    }

    private void syncDeviceAudioLibraryInWebView() {
        if (webView != null) {
            webView.post(() -> webView.evaluateJavascript(
                    "if(window.syncDeviceAudioLibrary)window.syncDeviceAudioLibrary();", null));
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == MEDIA_PERMISSION_REQUEST) {
            boolean audioGranted;
            if (Build.VERSION.SDK_INT >= 33) {
                audioGranted = ContextCompat.checkSelfPermission(this,
                        "android.permission.READ_MEDIA_AUDIO") == PackageManager.PERMISSION_GRANTED;
            } else {
                audioGranted = ContextCompat.checkSelfPermission(this,
                        "android.permission.READ_EXTERNAL_STORAGE") == PackageManager.PERMISSION_GRANTED;
            }
            if (audioGranted) syncDeviceAudioLibraryInWebView();
            else Toast.makeText(this,
                    "يلزم السماح بالوصول إلى ملفات الصوت لعرض مكتبة الهاتف",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void initNativeMediaSession() {
        mediaSession = new MediaSession(this, "NaghamBest");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { dispatchMediaCommand("play"); }
            @Override public void onPause() { dispatchMediaCommand("pause"); }
            @Override public void onStop() { dispatchMediaCommand("pause"); }
            @Override public void onSkipToNext() { dispatchMediaCommand("next"); }
            @Override public void onSkipToPrevious() { dispatchMediaCommand("previous"); }
            @Override public void onSeekTo(long position) {
                dispatchMediaCommand("seek:" + Math.max(0, position));
            }
        });
        mediaSession.setActive(true);
        publishNativePlaybackState(PlaybackState.STATE_PAUSED);
    }

    private void dispatchMediaCommand(String command) {
        if (webView == null) return;
        webView.post(() -> {
            if (webView == null) return;
            String js;
            if ("play".equals(command)) js = "window.__nativeHeadsetCommand&&window.__nativeHeadsetCommand('play')";
            else if ("pause".equals(command)) js = "window.__nativeHeadsetCommand&&window.__nativeHeadsetCommand('pause')";
            else if ("next".equals(command)) js = "window.__nativeHeadsetCommand&&window.__nativeHeadsetCommand('next')";
            else if ("previous".equals(command)) js = "window.__nativeHeadsetCommand&&window.__nativeHeadsetCommand('previous')";
            else if (command.startsWith("seek:")) js = "window.__nativeHeadsetCommand&&window.__nativeHeadsetCommand('seek'," + command.substring(5) + ")";
            else return;
            webView.evaluateJavascript(js, null);
        });
    }

    
    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "تشغيل الصوتيات",
                NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("التحكم في التشغيل وعرض المقطع الحالي");
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
    }

    private PendingIntent mediaActionIntent(String action, int reqCode) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setAction(action);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(this, reqCode, intent, flags);
    }

    private void showPlaybackNotification(int state) {
        try {
            ensureNotificationChannel();
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null || mediaSession == null) return;
            boolean isPlaying = (state == PlaybackState.STATE_PLAYING);
            Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
                : new Notification.Builder(this);

            builder.setSmallIcon(android.R.drawable.ic_media_play)
                   .setContentTitle(currentNotifTitle)
                   .setContentText(currentNotifArtist)
                   .setContentIntent(mediaActionIntent("ACTION_OPEN_PLAYER", 101))
                   .setOngoing(isPlaying)
                   .setOnlyAlertOnce(true)
                   .setVisibility(Notification.VISIBILITY_PUBLIC);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                Notification.MediaStyle style = new Notification.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2);
                builder.setStyle(style);
            }

            Notification.Action prevAct = new Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "السابق",
                mediaActionIntent("ACTION_MEDIA_PREV", 102)
            ).build();

            Notification.Action playPauseAct = new Notification.Action.Builder(
                isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                isPlaying ? "إيقاف" : "تشغيل",
                mediaActionIntent(isPlaying ? "ACTION_MEDIA_PAUSE" : "ACTION_MEDIA_PLAY", 103)
            ).build();

            Notification.Action nextAct = new Notification.Action.Builder(
                android.R.drawable.ic_media_next, "التالي",
                mediaActionIntent("ACTION_MEDIA_NEXT", 104)
            ).build();

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                builder.setActions(prevAct, playPauseAct, nextAct);
            }
            nm.notify(NOTIFICATION_ID, builder.build());
        } catch (Exception ignored) {}
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if ("ACTION_MEDIA_PLAY".equals(act)) dispatchMediaCommand("play");
        else if ("ACTION_MEDIA_PAUSE".equals(act)) dispatchMediaCommand("pause");
        else if ("ACTION_MEDIA_NEXT".equals(act)) dispatchMediaCommand("next");
        else if ("ACTION_MEDIA_PREV".equals(act)) dispatchMediaCommand("previous");
    }

    private void publishNativePlaybackState(int state) {
        if (mediaSession == null) return;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                | PlaybackState.ACTION_STOP;
        long position = state == PlaybackState.STATE_PLAYING ? safeNativePosition() : 0;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions).setState(state, position, 1.0f).build());
        showPlaybackNotification(state);
    }

    private long safeNativePosition() {
        try { return nativeMediaPlayer == null ? 0 : nativeMediaPlayer.getCurrentPosition(); }
        catch (Exception ignored) { return 0; }
    }

    private final class DeviceMediaBridge {
        @JavascriptInterface
        public String getAudioFiles() {
            if (Build.VERSION.SDK_INT >= 33) {
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        "android.permission.READ_MEDIA_AUDIO") != PackageManager.PERMISSION_GRANTED) {
                    return "[]";
                }
            } else if (ContextCompat.checkSelfPermission(MainActivity.this,
                    "android.permission.READ_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED) {
                return "[]";
            }

            JSONArray result = new JSONArray();
            String[] projection = {
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_MODIFIED
            };
            try (Cursor cursor = getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    MediaStore.Audio.Media.DATE_MODIFIED + " DESC")) {
                if (cursor == null) return "[]";
                int idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
                int titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
                int sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE);
                int durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(idColumn);
                    Uri uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                    JSONObject item = new JSONObject();
                    item.put("id", String.valueOf(id));
                    item.put("name", cursor.getString(titleColumn));
                    item.put("uri", uri.toString());
                    item.put("size", cursor.getLong(sizeColumn));
                    item.put("duration", Math.round(cursor.getLong(durationColumn) / 1000.0));
                    result.put(item);
                }
            } catch (Exception e) {
                return "[]";
            }
            return result.toString();
        }
    }

    private final class NativeMediaBridge {
        @JavascriptInterface
        public boolean open(String uriString, int startMilliseconds) {
            return open(uriString, startMilliseconds, false);
        }

        @JavascriptInterface
        public boolean open(String uriString, int startMilliseconds, boolean playWhenReady) {
            if (uriString == null || uriString.isEmpty()) return false;
            try {
                final long generation = ++nativeLoadGeneration;
                nativePendingPlay = playWhenReady;
                if (nativeMediaPlayer != null) {
                    nativeMediaPlayer.reset();
                } else {
                    nativeMediaPlayer = new MediaPlayer();
                }
                nativeMediaPlayer.setLooping(nativePlayerLooping);
                nativeMediaPlayer.setVolume(nativePlayerMuted ? 0f : 1f, nativePlayerMuted ? 0f : 1f);
                nativeMediaPlayer.setOnPreparedListener(mp -> nativePlayerHandler.post(() -> {
                    if (generation != nativeLoadGeneration || mp != nativeMediaPlayer) return;
                    if (startMilliseconds > 0) {
                        mp.seekTo(Math.min(startMilliseconds, mp.getDuration()));
                    }
                    if (playWhenReady || nativePendingPlay) {
                        try {
                            mp.start();
                            nativePendingPlay = false;
                            publishNativePlaybackState(PlaybackState.STATE_PLAYING);
                            webView.evaluateJavascript(
                                    "if(window.__nativeAudioPlay)window.__nativeAudioPlay();", null);
                        } catch (IllegalStateException ignored) {
                            nativePendingPlay = true;
                        }
                    } else publishNativePlaybackState(PlaybackState.STATE_PAUSED);
                    webView.evaluateJavascript(
                            "if(window.__nativeAudioLoaded)window.__nativeAudioLoaded("
                                    + mp.getDuration() + ");", null);
                }));
                nativeMediaPlayer.setOnCompletionListener(mp -> nativePlayerHandler.post(() -> {
                    if (generation != nativeLoadGeneration || mp != nativeMediaPlayer) return;
                    publishNativePlaybackState(PlaybackState.STATE_PAUSED);
                    webView.evaluateJavascript(
                            "if(window.__nativeAudioEnded)window.__nativeAudioEnded();", null);
                }));
                nativeMediaPlayer.setOnErrorListener((mp, what, extra) -> {
                    nativePlayerHandler.post(() ->
                            webView.evaluateJavascript(
                                    "if(window.__nativeAudioError)window.__nativeAudioError("
                                            + what + "," + extra + ");", null));
                    return true;
                });
                nativeMediaPlayer.setDataSource(MainActivity.this, Uri.parse(uriString));
                nativeMediaPlayer.prepareAsync();
                return true;
            } catch (Exception e) {
                nativePlayerHandler.post(() ->
                        webView.evaluateJavascript(
                                "if(window.__nativeAudioError)window.__nativeAudioError(-1,-1);", null));
                return false;
            }
        }

        @JavascriptInterface
        public void updateMetadata(String title, String artist) {
            if (mediaSession == null) return;
            try {
                currentNotifTitle = (title == null || title.trim().isEmpty()) ? "نغمة بست" : title;
            currentNotifArtist = (artist == null || artist.trim().isEmpty()) ? "مشغل الصوت" : artist;
            mediaSession.setMetadata(new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title == null ? "نغم الأفضل" : title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist == null ? "نغم الأفضل" : artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, "مكتبتي الصوتية (HD)")
                        .build());
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void play() {
            try {
                nativePendingPlay = true;
                if (nativeMediaPlayer != null) {
                    try {
                        nativeMediaPlayer.start();
                        nativePendingPlay = false;
                        publishNativePlaybackState(PlaybackState.STATE_PLAYING);
                    } catch (IllegalStateException ignored) {}
                    webView.evaluateJavascript(
                            "if(window.__nativeAudioPlay)window.__nativeAudioPlay();", null);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void pause() {
            try {
                nativePendingPlay = false;
                if (nativeMediaPlayer != null && nativeMediaPlayer.isPlaying()) {
                    nativeMediaPlayer.pause();
                }
                publishNativePlaybackState(PlaybackState.STATE_PAUSED);
                webView.evaluateJavascript(
                        "if(window.__nativeAudioPause)window.__nativeAudioPause();", null);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void stop() {
            try {
                nativeLoadGeneration++;
                nativePendingPlay = false;
                if (nativeMediaPlayer != null) {
                    nativeMediaPlayer.stop();
                    nativeMediaPlayer.reset();
                }
                publishNativePlaybackState(PlaybackState.STATE_STOPPED);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void seekTo(int milliseconds) {
            try {
                if (nativeMediaPlayer != null) {
                    nativeMediaPlayer.seekTo(Math.max(0, milliseconds));
                    publishNativePlaybackState(nativeMediaPlayer.isPlaying()
                            ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
                    webView.evaluateJavascript(
                            "if(window.__nativeAudioSeeked)window.__nativeAudioSeeked();", null);
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public int getDuration() {
            try {
                return nativeMediaPlayer == null ? 0 : nativeMediaPlayer.getDuration();
            } catch (Exception e) {
                return 0;
            }
        }

        @JavascriptInterface
        public int getPosition() {
            try {
                return nativeMediaPlayer == null ? 0 : nativeMediaPlayer.getCurrentPosition();
            } catch (Exception e) {
                return 0;
            }
        }

        @JavascriptInterface
        public boolean isPlaying() {
            try {
                return nativeMediaPlayer != null && nativeMediaPlayer.isPlaying();
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void setLooping(boolean looping) {
            nativePlayerLooping = looping;
            if (nativeMediaPlayer != null) nativeMediaPlayer.setLooping(looping);
        }

        @JavascriptInterface
        public void setMuted(boolean muted) {
            nativePlayerMuted = muted;
            if (nativeMediaPlayer != null) {
                float volume = muted ? 0f : 1f;
                nativeMediaPlayer.setVolume(volume, volume);
            }
        }

        @JavascriptInterface
        public void setPlaybackParams(float speed, float pitch) {
            if (nativeMediaPlayer == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
            try {
                android.media.PlaybackParams params = nativeMediaPlayer.getPlaybackParams();
                params.setSpeed(Math.max(0.5f, Math.min(2f, speed)));
                params.setPitch(Math.max(0.5f, Math.min(2f, pitch)));
                nativeMediaPlayer.setPlaybackParams(params);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void share(String uriString, String title) {
            if (uriString == null || uriString.isEmpty()) return;
            try {
                Intent intent = new Intent(Intent.ACTION_SEND);
                intent.setType("audio/*");
                intent.putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString));
                intent.putExtra(Intent.EXTRA_TITLE, title);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                MainActivity.this.startActivity(Intent.createChooser(intent, "مشاركة المقطع"));
            } catch (Exception e) {
                Toast.makeText(MainActivity.this, "تعذر مشاركة المقطع", Toast.LENGTH_SHORT).show();
            }
        }

        @JavascriptInterface
        public void edit(String uriString, String title) {
            if (uriString == null || uriString.isEmpty()) return;
            try {
                Intent intent = new Intent(Intent.ACTION_EDIT);
                intent.setDataAndType(Uri.parse(uriString), "audio/*");
                intent.putExtra(Intent.EXTRA_TITLE, title);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                MainActivity.this.startActivity(Intent.createChooser(intent, "قص المقطع"));
            } catch (Exception e) {
                Toast.makeText(MainActivity.this, "لا يوجد محرر صوت متاح لهذا الملف", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void persistReadPermission(Uri uri, int takeFlags) {
        try {
            getContentResolver().takePersistableUriPermission(uri, takeFlags);
        } catch (Exception ignored) {}
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        if (webView != null) webView.saveState(out);
        super.onSaveInstanceState(out);
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
        if (nativeMediaPlayer != null) {
            try {
                nativeMediaPlayer.stop();
            } catch (Exception ignored) {}
            nativeMediaPlayer.release();
            nativeMediaPlayer = null;
        }
        if (webView != null) { webView.stopLoading(); webView.destroy(); webView = null; }
        if (mediaSession != null) {
            try { mediaSession.setActive(false); mediaSession.release(); } catch (Exception ignored) {}
            mediaSession = null;
        }
        super.onDestroy();
    }
}
