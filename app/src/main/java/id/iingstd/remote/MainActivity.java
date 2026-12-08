package id.iingstd.remote;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.widget.*;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLSocket;

public final class MainActivity extends Activity {
    private static final int MINT = 0xff46e2c3, WHITE = 0xffecfff9, MUTED = 0xffa2c3b9, PANEL = 0xff102320;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView hostStatus, hostCredentials, clientStatus, telemetry;
    private EditText address, pin, fingerprint;
    private Button approve, startShare, connect, disconnect, home, back, keyboard;
    private Mirror mirror;
    private LinearLayout page, setup;
    private NsdManager.DiscoveryListener discovery;
    private final Map<String, String> discovered = new LinkedHashMap<>();
    private final ArrayDeque<NsdServiceInfo> pending = new ArrayDeque<>();
    private boolean resolving;
    private volatile Client client;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            refreshHost();
            ui.postDelayed(this, 400);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        page = column();
        page.setBackgroundColor(0xff000000);
        page.setPadding(dp(14), dp(8), dp(14), dp(8));
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(dp(14) + insets.getSystemWindowInsetLeft(), dp(8) + insets.getSystemWindowInsetTop(),
                    dp(14) + insets.getSystemWindowInsetRight(), dp(8) + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        LinearLayout header = row();
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setContentDescription("Logo IING-STD");
        header.addView(logo, new LinearLayout.LayoutParams(dp(47), dp(47)));
        TextView title = text("IING-STD Remote Control", 21, WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(9), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(header);

        ScrollView scroll = new ScrollView(this);
        setup = column();
        scroll.addView(setup);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout host = card(setup, "Bagikan layar HP ini");
        hostStatus = text("", 14, MUTED);
        host.addView(hostStatus);
        hostCredentials = text("", 14, WHITE);
        hostCredentials.setTextIsSelectable(true);
        host.addView(hostCredentials);
        startShare = button(host, "Mulai berbagi", this::requestProjection);
        approve = button(host, "Tinjau permintaan sesi", this::approval);
        button(host, "Aksesibilitas untuk kontrol", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(host, "Hentikan berbagi", () -> stopService(new Intent(this, ShareService.class)));

        LinearLayout controller = card(setup, "Kendalikan HP lain");
        button(controller, "Cari HP di Wi-Fi lokal", this::showDiscovered);
        address = field(controller, "Alamat IP Wi-Fi atau Tailscale", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        pin = field(controller, "PIN 8 angka", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pin.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8)});
        fingerprint = field(controller, "Fingerprint SHA-256 dari HP tujuan", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fingerprint.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(95)});
        connect = button(controller, "Hubungkan", this::connect);
        clientStatus = text("", 14, MUTED);
        controller.addView(clientStatus);

        mirror = new Mirror();
        mirror.setVisibility(View.GONE);
        page.addView(mirror, new LinearLayout.LayoutParams(-1, 0, 1));
        telemetry = text("", 14, MUTED);
        telemetry.setVisibility(View.GONE);
        page.addView(telemetry);
        LinearLayout controls = row();
        back = button(controls, "Back", () -> send("BACK"));
        home = button(controls, "Home", () -> send("HOME"));
        keyboard = button(controls, "Ketik", this::textInput);
        disconnect = button(controls, "Putus", () -> closeClient("Sesi diputus."));
        controls.setVisibility(View.GONE);
        page.addView(controls);
        setContentView(page);
    }

    @Override protected void onStart() {
        super.onStart();
        ui.post(refresh);
        startDiscovery();
    }

    @Override protected void onStop() {
        ui.removeCallbacks(refresh);
        stopDiscovery();
        closeClient("Pengendali ditutup.");
        super.onStop();
    }

    private void refreshHost() {
        ShareService active = ShareService.current;
        startShare.setEnabled(active == null);
        approve.setVisibility(active != null && active.requester() != null ? View.VISIBLE : View.GONE);
        hostStatus.setText(ShareService.lastStatus + (RemoteInput.instance == null
                ? "\nAksesibilitas kontrol nonaktif." : "\nAksesibilitas kontrol tersedia."));
        String details = active == null || active.pin() == null || active.pin().isEmpty() ? ""
                : "PIN   " + active.pin() + "\nIP   " + addresses() + "\nFingerprint SHA-256\n" + active.fingerprint();
        if (!details.contentEquals(hostCredentials.getText())) hostCredentials.setText(details);
        hostCredentials.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private String addresses() {
        ArrayList<String> ips = new ArrayList<>();
        try {
            for (NetworkInterface iface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!iface.isUp() || iface.isLoopback()) continue;
                for (InetAddress ip : Collections.list(iface.getInetAddresses()))
                    if (ip instanceof Inet4Address && !ip.isLinkLocalAddress()) ips.add(ip.getHostAddress());
            }
        } catch (SocketException ignored) {}
        return ips.isEmpty() ? "Lihat pengaturan Wi-Fi/Tailscale" : String.join("  •  ", ips);
    }

    private void requestProjection() {
        if (client != null || ShareService.current != null) return;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 59);
            return;
        }
        NotificationManager notifications = getSystemService(NotificationManager.class);
        NotificationChannel sharing = notifications.getNotificationChannel(ShareService.CHANNEL);
        if (!notifications.areNotificationsEnabled()
                || (sharing != null && sharing.getImportance() == NotificationManager.IMPORTANCE_NONE)) {
            hostStatus.setText("Aktifkan notifikasi untuk memulai berbagi.");
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            return;
        }
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        Intent intent = Build.VERSION.SDK_INT >= 34
                ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : manager.createScreenCaptureIntent();
        startActivityForResult(intent, 60);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 59 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) requestProjection();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 60 && result == RESULT_OK && data != null)
            startForegroundService(new Intent(this, ShareService.class).putExtra("projection", data));
    }

    private void approval() {
        ShareService host = ShareService.current;
        if (host == null || host.requester() == null) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Setujui sesi masuk?")
                .setMessage("Alamat pengendali " + host.requester() + "\nPilih jenis akses untuk sesi ini.")
                .setNegativeButton("Tolak", (d,w) -> host.decide(false, false))
                .setPositiveButton("Hanya lihat layar", (d,w) -> host.decide(true, false));
        if (RemoteInput.instance != null)
            dialog.setNeutralButton("Layar dan kontrol", (d,w) -> host.decide(true, true));
        dialog.show();
    }

    private void connect() {
        if (client != null || ShareService.current != null) return;
        String target = address.getText().toString().trim();
        String code = pin.getText().toString();
        String identity = Wire.fingerprint(fingerprint.getText().toString());
        if (!target.matches("[A-Za-z0-9.\\-:]{1,253}") || !code.matches("[0-9]{8}") || identity.isEmpty()) {
            clientStatus.setText("Isi alamat, PIN 8 angka, dan fingerprint SHA-256 perangkat tujuan.");
            return;
        }
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(pin.getWindowToken(), 0);
        Client session = new Client(target, code, identity);
        client = session;
        pin.setText("");
        connect.setEnabled(false);
        startShare.setEnabled(false);
        clientStatus.setText("Menghubungkan TLS…");
        new Thread(session::run, "iing-controller").start();
    }

    private void closeClient(String reason) {
        Client old = client;
        if (old == null) return;
        client = null;
        old.close();
        clientStatus.setText(reason);
        connect.setEnabled(true);
        ((View)setup.getParent()).setVisibility(View.VISIBLE);
        mirror.setVisibility(View.GONE);
        mirror.clear();
        telemetry.setVisibility(View.GONE);
        ((View)disconnect.getParent()).setVisibility(View.GONE);
    }

    private void showSession(Client owner, boolean control) {
        if (client != owner) return;
        ((View)setup.getParent()).setVisibility(View.GONE);
        mirror.setVisibility(View.VISIBLE);
        telemetry.setVisibility(View.VISIBLE);
        telemetry.setText("Sesi TLS aktif · " + (control ? "kontrol diizinkan" : "hanya layar"));
        ((View)disconnect.getParent()).setVisibility(View.VISIBLE);
        home.setEnabled(control);
        back.setEnabled(control);
        keyboard.setEnabled(control);
    }

    private void send(String command) {
        Client active = client;
        if (active != null && active.control && mirror.geometry != 0)
            active.send(mirror.geometry, command);
    }

    private void textInput() {
        EditText entry = new EditText(this);
        entry.setHint("Teks untuk kolom aktif di HP tujuan");
        entry.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(1000)});
        new AlertDialog.Builder(this).setTitle("Kirim teks").setView(entry).setNegativeButton("Batal", null)
                .setPositiveButton("Kirim", (dialog, which) -> send("TEXT " + entry.getText())).show();
    }

    private final class Client {
        final String target, code, identity;
        final ScheduledThreadPoolExecutor writer = new ScheduledThreadPoolExecutor(1);
        volatile SSLSocket socket;
        volatile DataOutputStream out;
        volatile boolean closed, control;
        Bitmap pendingBitmap;
        int pendingGeometry;
        boolean posted;

        Client(String target, String code, String identity) {
            this.target = target; this.code = code; this.identity = identity;
            writer.setRemoveOnCancelPolicy(true);
        }

        void run() {
            String result = "Sesi berakhir.";
            try (SSLSocket opened = Tls.connect(target, identity)) {
                socket = opened;
                if (closed) return;
                DataOutputStream stream = new DataOutputStream(new BufferedOutputStream(opened.getOutputStream()));
                DataInputStream in = new DataInputStream(new BufferedInputStream(opened.getInputStream()));
                stream.write(Wire.VERSION.getBytes(StandardCharsets.US_ASCII));
                stream.write(code.getBytes(StandardCharsets.US_ASCII));
                stream.flush();
                ui.post(() -> { if (client == this) clientStatus.setText("Menunggu persetujuan HP tujuan…"); });
                opened.setSoTimeout(55_000);
                int permission = in.readUnsignedByte();
                if (permission != 1 && permission != 2) throw new IOException("PIN salah, sesi kedaluwarsa, atau akses ditolak.");
                out = stream;
                control = permission == 2;
                opened.setSoTimeout(15_000);
                writer.scheduleAtFixedRate(() -> write(Wire.KEEPALIVE, new byte[0]), 0, 3, TimeUnit.SECONDS);
                ui.post(() -> showSession(this, control));
                while (!closed) Wire.receive(in, false, this::packet);
            } catch (Exception failure) {
                if (!closed) {
                    if (failure instanceof javax.net.ssl.SSLHandshakeException) result = "TLS gagal. Cocokkan fingerprint HP tujuan.";
                    else if (failure instanceof SocketTimeoutException) result = "Waktu tunggu habis. Periksa jaringan dan persetujuan sesi.";
                    else if (failure.getMessage() != null && failure.getMessage().startsWith("PIN")) result = failure.getMessage();
                    else result = "Koneksi berakhir atau alamat HP tujuan tidak dapat dijangkau.";
                }
            } finally {
                close();
                String message = result;
                ui.post(() -> { if (client == this) closeClient(message); });
            }
        }

        void send(int geometry, String command) {
            byte[] text = command.getBytes(StandardCharsets.UTF_8);
            if (closed || !control || text.length + 4 > Wire.MAX_TEXT || writer.getQueue().size() >= 16) return;
            byte[] packet = ByteBuffer.allocate(text.length + 4).putInt(geometry).put(text).array();
            try { writer.execute(() -> write(Wire.INPUT, packet)); }
            catch (RejectedExecutionException ignored) {}
        }

        void write(int type, byte[] bytes) {
            if (closed || out == null) return;
            try { Wire.write(out, type, bytes); }
            catch (IOException failure) { close(); }
        }

        void packet(int type, byte[] bytes) {
            if (type == Wire.STATUS) {
                String value = new String(bytes, StandardCharsets.UTF_8);
                ui.post(() -> { if (client == this) telemetry.setText(value); });
            }
            if (type != Wire.FRAME || bytes.length <= 4) return;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 4, bytes.length - 4, options);
            if (options.outWidth < 1 || options.outHeight < 1 || options.outWidth > 960 || options.outHeight > 960) return;
            options.inJustDecodeBounds = false;
            Bitmap frame = BitmapFactory.decodeByteArray(bytes, 4, bytes.length - 4, options);
            if (frame == null) return;
            synchronized (this) {
                if (closed) { frame.recycle(); return; }
                if (pendingBitmap != null) pendingBitmap.recycle();
                pendingBitmap = frame;
                pendingGeometry = ByteBuffer.wrap(bytes).getInt();
                if (!posted) {
                    posted = true;
                    ui.post(this::deliverFrame);
                }
            }
        }

        void deliverFrame() {
            Bitmap frame;
            int geometry;
            synchronized (this) {
                frame = pendingBitmap;
                geometry = pendingGeometry;
                pendingBitmap = null;
                posted = false;
            }
            if (frame == null) return;
            if (client == this && !closed) mirror.update(frame, geometry);
            else frame.recycle();
        }

        void close() {
            closed = true;
            writer.shutdownNow();
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            synchronized (this) {
                if (pendingBitmap != null) pendingBitmap.recycle();
                pendingBitmap = null;
            }
        }
    }

    private final class Mirror extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF frame = new RectF();
        private Bitmap bitmap;
        private int geometry, startGeometry;
        private float downX, downY;
        private long downAt;

        Mirror() { super(MainActivity.this); setContentDescription("Layar HP tujuan"); }

        void update(Bitmap image, int id) {
            bitmap = image;
            geometry = id;
            invalidate();
        }

        void clear() {
            bitmap = null;
            geometry = 0;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap == null) return;
            float scale = Math.min(getWidth() / (float)bitmap.getWidth(), getHeight() / (float)bitmap.getHeight());
            float width = bitmap.getWidth() * scale, height = bitmap.getHeight() * scale;
            float x = (getWidth() - width) / 2, y = (getHeight() - height) / 2;
            frame.set(x, y, x + width, y + height);
            canvas.drawBitmap(bitmap, null, frame, paint);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent event) {
            if (bitmap == null || client == null || !client.control) return false;
            float x = event.getX(), y = event.getY();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                if (!frame.contains(x, y)) return false;
                downX = (x - frame.left) / frame.width();
                downY = (y - frame.top) / frame.height();
                downAt = event.getEventTime();
                startGeometry = geometry;
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_UP && geometry == startGeometry) {
                float endX = Math.min(1, Math.max(0, (x - frame.left) / frame.width()));
                float endY = Math.min(1, Math.max(0, (y - frame.top) / frame.height()));
                int duration = (int)Math.max(40, Math.min(1000, event.getEventTime() - downAt));
                send("GESTURE " + downX + " " + downY + " " + endX + " " + endY + " " + duration);
                performClick();
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }

    private void startDiscovery() {
        if (discovery != null) return;
        NsdManager manager = getSystemService(NsdManager.class);
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onStartDiscoveryFailed(String type, int error) {
                ui.post(() -> { if (discovery == this) stopDiscovery(); });
            }
            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onServiceFound(NsdServiceInfo service) {
                ui.post(() -> {
                    if (discovery != this || discovered.containsKey(service.getServiceName()) || pending.size() >= 32) return;
                    pending.add(service);
                    resolveNext();
                });
            }
            @Override public void onServiceLost(NsdServiceInfo service) {
                ui.post(() -> { if (discovery == this) discovered.remove(service.getServiceName()); });
            }
        };
        try { manager.discoverServices(Wire.TYPE, NsdManager.PROTOCOL_DNS_SD, discovery); }
        catch (RuntimeException unsupported) { discovery = null; }
    }

    private void resolveNext() {
        if (discovery == null || resolving || pending.isEmpty()) return;
        NsdManager.DiscoveryListener run = discovery;
        NsdServiceInfo next = pending.remove();
        resolving = true;
        try {
            getSystemService(NsdManager.class).resolveService(next, new NsdManager.ResolveListener() {
                public void onResolveFailed(NsdServiceInfo service, int error) { ui.post(() -> complete(null)); }
                public void onServiceResolved(NsdServiceInfo service) { ui.post(() -> complete(service)); }
                private void complete(NsdServiceInfo service) {
                    if (discovery != run) return;
                    resolving = false;
                    if (service != null && service.getPort() == Wire.PORT && service.getHost() != null
                            && discovered.size() < 32)
                        discovered.put(service.getServiceName(), service.getHost().getHostAddress());
                    resolveNext();
                }
            });
        } catch (RuntimeException error) {
            resolving = false;
            resolveNext();
        }
    }

    private void stopDiscovery() {
        if (discovery == null) return;
        try { getSystemService(NsdManager.class).stopServiceDiscovery(discovery); }
        catch (RuntimeException ignored) {}
        discovery = null;
        resolving = false;
        discovered.clear();
        pending.clear();
    }

    private void showDiscovered() {
        startDiscovery();
        if (discovered.isEmpty()) {
            clientStatus.setText("Sedang mencari di Wi-Fi lokal. Mulai berbagi di HP tujuan atau masukkan alamat IP.");
            return;
        }
        String[] labels = discovered.entrySet().stream().map(e -> e.getKey() + " · " + e.getValue()).toArray(String[]::new);
        String[] ips = discovered.values().toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("Perangkat di Wi-Fi lokal").setItems(labels,
                (dialog, which) -> address.setText(ips[which])).setNegativeButton("Tutup", null).show();
    }

    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); return v;
    }
    private LinearLayout card(LinearLayout parent, String heading) {
        LinearLayout card = column();
        card.setPadding(dp(12), dp(12), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PANEL);
        bg.setCornerRadius(dp(15));
        card.setBackground(bg);
        TextView title = text(heading, 18, WHITE);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(9);
        parent.addView(card, params);
        return card;
    }
    private Button button(LinearLayout parent, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(MINT);
        button.setOnClickListener(v -> action.run());
        if (parent.getOrientation() == LinearLayout.HORIZONTAL)
            parent.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        else parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }
    private EditText field(LinearLayout parent, String hint, int inputType) {
        EditText v = new EditText(this);
        v.setSingleLine(true);
        v.setInputType(inputType);
        v.setTextSize(14);
        v.setHint(hint);
        v.setSaveEnabled(false);
        v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        parent.addView(v);
        return v;
    }
}
