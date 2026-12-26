package org.freedigitalsignboard;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.VideoView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int DARK = 0xff18221c;
    private static final int MINT = 0xffccfd87;
    private static final int WHITE = 0xfff5f7ef;
    private static final int SECONDARY = 0xffc1cdc2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final List<PlaylistStore.Slide> slides = new ArrayList<>();
    private final Runnable timer = this::tick;
    private FrameLayout root;
    private FrameLayout display;
    private ScrollView settings;
    private TextView pairCode;
    private PlaylistStore store;
    private VideoView video;
    private EditServer server;
    private WifiAddress editingAddress;
    private boolean running;
    private boolean starting;
    private int startVersion;
    private String settingsMessage = "";
    private long revision = -1;
    private int playing = -1;
    private int renderVersion;
    private long advanceAt;
    private String lastSnapshot = "";

    private record WifiAddress(Inet4Address address, int prefix) {}

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        display = new FrameLayout(this);
        root.addView(display, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        immersive();
        try {
            store = new PlaylistStore(getFilesDir().toPath().resolve("signboard"));
        } catch (Exception failure) {
            showNotice("Could not load the playlist", "Restart the app. If the problem continues, check the device storage.");
        }
    }

    @Override protected void onStart() {
        super.onStart();
        running = true;
        playing = -2;
        tick();
    }

    @Override protected void onStop() {
        running = false;
        main.removeCallbacks(timer);
        hideSettings();
        stopEditing();
        clearVideo();
        renderVersion++;
        super.onStop();
    }

    @Override protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    private void immersive() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_UP && event.getRepeatCount() == 0) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && settings != null) {
                hideSettings();
                return true;
            }
            if (settings == null && (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_CENTER
                    || event.getKeyCode() == KeyEvent.KEYCODE_ENTER || event.getKeyCode() == KeyEvent.KEYCODE_MENU)) {
                showSettings();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void tick() {
        if (!running) return;
        if (server != null && (!server.open() || !editingAddress.equals(wifiAddress()))) {
            stopEditing();
            settingsMessage = "Editing ended or the Wi-Fi connection changed.";
            if (settings != null) showSettings();
        } else if (server != null && server.paired() && pairCode != null) {
            pairCode.setText(R.string.controller_paired);
        }
        if (store != null) updatePlaylist();
        main.postDelayed(timer, 500);
    }

    private void updatePlaylist() {
        try {
            String snapshot = store.snapshot();
            if (!lastSnapshot.equals(snapshot)) {
                JSONObject data = new JSONObject(snapshot);
                if (revision != data.getLong("revision")) {
                    List<PlaylistStore.Slide> newSlides = new ArrayList<>();
                    JSONArray entries = data.getJSONArray("slides");
                    for (int i = 0; i < entries.length(); i++) {
                        newSlides.add(PlaylistStore.parseSlide(entries.getJSONObject(i)));
                    }
                    slides.clear();
                    slides.addAll(newSlides);
                    revision = data.getLong("revision");
                    playing = -2;
                }
                lastSnapshot = snapshot;
            }
            LocalTime now = LocalTime.now();
            if (playing < 0 || !slides.get(playing).active(now) || SystemClock.elapsedRealtime() >= advanceAt) {
                nextSlide(now);
            }
        } catch (JSONException failure) {
            showNotice("Could not read the playlist", "Press OK to open editing and publish a new playlist.");
        }
    }

    private void nextSlide(LocalTime now) {
        int start = playing < 0 ? 0 : playing + 1;
        for (int i = 0; i < slides.size(); i++) {
            int index = (start + i) % slides.size();
            PlaylistStore.Slide slide = slides.get(index);
            if (slide.active(now)) {
                advanceAt = SystemClock.elapsedRealtime() + slide.seconds() * 1000L;
                if (index != playing || slide.layout().equals("video")) showSlide(slide);
                playing = index;
                return;
            }
        }
        if (playing != -1) showNotice("No slides right now", "Press OK to open editing. Scheduled slides will appear automatically.");
        playing = -1;
    }

    private void showSlide(PlaylistStore.Slide slide) {
        resetDisplay();
        int[] palette = switch (slide.theme()) {
            case "paper" -> new int[]{0xfff0eadc, 0xff212820, 0xff436345};
            case "plum" -> new int[]{0xff492439, 0xfffff1e6, 0xffffc4a8};
            case "slate" -> new int[]{0xff192f47, 0xfff2f6ff, 0xffa9cbff};
            default -> new int[]{DARK, WHITE, MINT};
        };
        if (slide.layout().equals("image") || slide.layout().equals("video")) {
            showMedia(slide);
            return;
        }
        boolean event = slide.layout().equals("event");
        LinearLayout content = column();
        content.setGravity(event ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        content.setPadding(dp(56), dp(32), dp(56), dp(32));
        content.setBackgroundColor(palette[0]);
        display.addView(content, new FrameLayout.LayoutParams(-1, -1));

        TextView label = text(slide.label(), 12, palette[2], true);
        label.setLetterSpacing(.15f);
        label.setMaxLines(1);
        if (!slide.label().isEmpty()) content.addView(label);
        TextView title = text(slide.title(), slide.layout().equals("menu") ? 34 : 46, palette[1], true);
        title.setMaxLines(2);
        title.setAutoSizeTextTypeUniformWithConfiguration(24, slide.layout().equals("menu") ? 34 : 46, 2,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        title.setHeight(dp(slide.layout().equals("menu") ? 62 : 112));
        title.setGravity(event ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        content.addView(title, new LinearLayout.LayoutParams(-1, -2));

        if (slide.layout().equals("menu") || slide.layout().equals("directions")) {
            if (!slide.body().isEmpty()) {
                for (String line : slide.body().split("\n")) {
                    LinearLayout row = new LinearLayout(this);
                    String[] columns = line.split("\\|", 2);
                    TextView name = text(columns[0].trim(), 19, palette[1], false);
                    name.setSingleLine(true);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.addView(name, new LinearLayout.LayoutParams(0, dp(30), 1));
                    if (columns.length == 2) {
                        TextView detail = text(columns[1].trim(), 19, palette[2], true);
                        detail.setSingleLine(true);
                        detail.setMaxWidth(dp(140));
                        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        row.addView(detail);
                    }
                    content.addView(row);
                }
            }
        } else if (!slide.body().isEmpty()) {
            TextView body = text(slide.body(), 22, palette[1], false);
            body.setGravity(event ? Gravity.CENTER : Gravity.START);
            body.setMaxLines(6);
            body.setEllipsize(android.text.TextUtils.TruncateAt.END);
            content.addView(body, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void showMedia(PlaylistStore.Slide slide) {
        Path file = store.asset(slide.asset());
        if (file == null) {
            mediaFailed();
            return;
        }
        if (slide.layout().equals("video")) {
            video = new VideoView(this);
            VideoView player = video;
            display.addView(player, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            player.setOnPreparedListener(media -> {
                if (video == player) {
                    media.setVolume(0f, 0f);
                    player.start();
                }
            });
            player.setOnCompletionListener(media -> {
                if (video == player) nextSlide(LocalTime.now());
            });
            player.setOnErrorListener((media, what, extra) -> {
                if (video == player) mediaFailed();
                return true;
            });
            player.setVideoPath(file.toString());
            return;
        }

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        display.addView(image, new FrameLayout.LayoutParams(-1, -1));
        int version = renderVersion;
        int width = Math.max(1280, display.getWidth());
        int height = Math.max(720, display.getHeight());
        background.execute(() -> {
            Bitmap bitmap = decodeImage(file, width, height);
            main.post(() -> {
                if (running && version == renderVersion) {
                    if (bitmap == null) mediaFailed();
                    else image.setImageBitmap(bitmap);
                } else if (bitmap != null) {
                    bitmap.recycle();
                }
            });
        });
    }

    private static Bitmap decodeImage(Path file, int width, int height) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.toString(), options);
        if (options.outWidth < 1 || options.outHeight < 1
                || options.outWidth > 12000 || options.outHeight > 12000) return null;
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > width
                || options.outHeight / options.inSampleSize > height) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(file.toString(), options);
    }

    private void mediaFailed() {
        showNotice("This media cannot play", "Check the file format in the dashboard.");
        advanceAt = SystemClock.elapsedRealtime() + 4000;
    }

    private void resetDisplay() {
        renderVersion++;
        clearVideo();
        display.removeAllViews();
        display.setBackgroundColor(Color.BLACK);
    }

    private void clearVideo() {
        VideoView previous = video;
        video = null;
        if (previous != null) previous.stopPlayback();
    }

    private void showNotice(String title, String message) {
        resetDisplay();
        LinearLayout content = column();
        content.setPadding(dp(48), dp(36), dp(48), dp(36));
        content.setGravity(Gravity.CENTER);
        content.setBackgroundColor(DARK);
        content.addView(text(title, 36, WHITE, true));
        content.addView(text(message, 17, SECONDARY, false));
        display.addView(content, new FrameLayout.LayoutParams(-1, -1));
    }

    private WifiAddress wifiAddress() {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            LinkProperties properties = manager.getLinkProperties(network);
            if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                if (link.getAddress() instanceof Inet4Address ipv4 && ipv4.isSiteLocalAddress()
                        && link.getPrefixLength() >= 8 && link.getPrefixLength() < 32) {
                    return new WifiAddress(ipv4, link.getPrefixLength());
                }
            }
        }
        return null;
    }

    private void startEditing() {
        if (starting || server != null || store == null) return;
        WifiAddress wifi = wifiAddress();
        if (wifi == null) {
            settingsMessage = "Connect the TV to a private IPv4 Wi-Fi network, then try again.";
            showSettings();
            return;
        }
        starting = true;
        int version = ++startVersion;
        settingsMessage = "Starting the secure dashboard…";
        showSettings();
        background.execute(() -> {
            EditServer opened;
            try {
                TlsIdentity identity = TlsIdentity.create(wifi.address());
                opened = new EditServer(wifi.address(), wifi.prefix(), EditServer.PORT, store,
                        file -> getAssets().open("dashboard/" + file), identity, SystemClock::elapsedRealtime);
            } catch (Exception failure) {
                main.post(() -> {
                    if (version != startVersion || !running) return;
                    starting = false;
                    settingsMessage = "Could not open editing. Check Wi-Fi and that port 8443 is available.";
                    if (settings != null) showSettings();
                });
                return;
            }
            main.post(() -> {
                if (version != startVersion || !running || !wifi.equals(wifiAddress())) {
                    opened.close();
                    if (version == startVersion && running) {
                        starting = false;
                        settingsMessage = "Wi-Fi changed. Start a new editing session.";
                        if (settings != null) showSettings();
                    }
                    return;
                }
                server = opened;
                editingAddress = wifi;
                starting = false;
                settingsMessage = "";
                if (settings != null) showSettings();
            });
        });
    }

    private void stopEditing() {
        startVersion++;
        starting = false;
        EditServer previous = server;
        server = null;
        editingAddress = null;
        if (previous != null) previous.close();
    }

    private void hideSettings() {
        if (settings != null) root.removeView(settings);
        settings = null;
        pairCode = null;
    }

    private void showSettings() {
        hideSettings();
        settings = new ScrollView(this);
        settings.setBackgroundColor(DARK);
        root.addView(settings, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout content = column();
        content.setPadding(dp(48), dp(22), dp(48), dp(20));
        settings.addView(content, new ScrollView.LayoutParams(-1, -2));
        TextView brand = text("FREE DIGITAL SIGNBOARD", 12, MINT, true);
        brand.setLetterSpacing(.15f);
        content.addView(brand);
        content.addView(text("Edit this screen", 34, WHITE, true));

        if (server == null) {
            content.addView(text(settingsMessage.isEmpty()
                    ? "Open editing, then connect from a browser on the same Wi-Fi. Editing closes after 20 minutes."
                    : settingsMessage, 16, SECONDARY, false));
        } else {
            LinearLayout connection = new LinearLayout(this);
            connection.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout instructions = column();
            connection.addView(instructions, new LinearLayout.LayoutParams(0, -2, 1));
            instructions.addView(text(server.url(), 21, WHITE, true));
            String code = server.code();
            pairCode = text(server.paired() ? getString(R.string.controller_paired)
                    : code.substring(0, 4) + " " + code.substring(4, 8) + " " + code.substring(8), 26, MINT, true);
            pairCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            instructions.addView(pairCode);
            instructions.addView(text("Compare the browser certificate’s SHA-256 fingerprint before entering the code.",
                    13, SECONDARY, false));
            TextView fingerprint = text(server.fingerprint(), 12, WHITE, false);
            fingerprint.setTypeface(Typeface.MONOSPACE);
            instructions.addView(fingerprint);
            ImageView qr = new ImageView(this);
            qr.setImageBitmap(qrCode(server.url()));
            qr.setContentDescription("QR code for the TV dashboard address");
            connection.addView(qr, new LinearLayout.LayoutParams(dp(108), dp(108)));
            content.addView(connection);
        }

        LinearLayout actions = new LinearLayout(this);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-1, -2);
        actionParams.topMargin = dp(12);
        content.addView(actions, actionParams);
        Button primary;
        if (server != null || starting) {
            primary = action(actions, "Stop editing", () -> {
                stopEditing();
                settingsMessage = "Editing stopped.";
                showSettings();
            });
        } else {
            primary = action(actions, "Open editing", this::startEditing);
            primary.setEnabled(store != null);
        }
        action(actions, "Return to display", this::hideSettings);
        primary.requestFocus();
    }

    private Button action(LinearLayout container, String label, Runnable listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(DARK);
        button.setPadding(dp(14), 0, dp(14), 0);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, rounded(MINT));
        states.addState(new int[]{}, rounded(WHITE));
        button.setBackground(states);
        button.setOnClickListener(view -> listener.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(42));
        params.setMarginEnd(dp(10));
        container.addView(button, params);
        return button;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(8));
        return drawable;
    }

    private static Bitmap qrCode(String url) {
        try {
            BitMatrix matrix = new MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, 220, 220);
            int size = matrix.getWidth();
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) pixels[y * size + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
            return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        } catch (com.google.zxing.WriterException failure) {
            return null;
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
