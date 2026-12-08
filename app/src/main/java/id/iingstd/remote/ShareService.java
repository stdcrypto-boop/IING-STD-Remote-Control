package id.iingstd.remote;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.*;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.*;

public final class ShareService extends Service {
    static final String STOP = "stop";
    static volatile ShareService current;
    static volatile String lastStatus = "Berbagi layar nonaktif.";
    static final String CHANNEL = "share";
    private static final int NOTIFICATION = 17;
    private static final long SESSION_LIMIT_MS = 30 * 60_000L;
    private static final long PIN_WINDOW_MS = 120_000L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object sockets = new Object();
    private SSLServerSocket listener;
    private SSLSocket peer;
    private volatile boolean ended;
    private volatile boolean streaming;
    private volatile boolean inputEnabled;
    private volatile int rotationId;
    private volatile String pin = "";
    private volatile String fingerprint = "";
    private volatile String requester;
    private volatile CountDownLatch approval;
    private volatile boolean approved;
    private NsdManager.RegistrationListener advertisement;
    private MediaProjection projection;
    private HandlerThread captureThread;
    private Handler capture;
    private VirtualDisplay display;
    private ImageReader reader;
    private Bitmap bitmap;
    private ByteBuffer pixels;
    private int width, height;
    private volatile long lastFrame;
    private volatile int displayRotation = -1;
    private volatile boolean fullDisplay;
    private boolean screenReceiverRegistered;
    private final Runnable endAtLimit = () -> halt("Batas sesi 30 menit tercapai.");
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) halt("Sesi berakhir saat layar HP tujuan mati.");
        }
    };
    private long lastRemoteCommand;
    private int capturedWidth, capturedHeight;

    boolean isStreaming() { return streaming && !ended; }
    String pin() { return pin; }
    String fingerprint() { return fingerprint; }
    String requester() { return requester; }

    boolean allowsInput(int geometry) {
        return current == this && !ended && streaming && inputEnabled && fullDisplay && geometry == rotationId
                && displayRotation == getSystemService(WindowManager.class).getDefaultDisplay().getRotation();
    }

    void displaySize(int[] dest) {
        DisplayMetrics metrics = metrics();
        dest[0] = metrics.widthPixels;
        dest[1] = metrics.heightPixels;
    }

    void decide(boolean accept, boolean control) {
        CountDownLatch waiting = approval;
        if (waiting == null || ended) return;
        approved = accept;
        inputEnabled = accept && control && RemoteInput.instance != null;
        waiting.countDown();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            halt("Sesi dihentikan.");
            return START_NOT_STICKY;
        }
        if (current == this) return START_NOT_STICKY;
        current = this;
        startForeground(NOTIFICATION, notification("Menunggu pengendali"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        try {
            Intent data = intent.getParcelableExtra("projection");
            if (data == null) throw new IllegalArgumentException();
            projection = getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK, data);
            if (projection == null) throw new IllegalStateException();
            IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, screen, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenOff, screen);
            screenReceiverRegistered = true;
            captureThread = new HandlerThread("iing-capture");
            captureThread.start();
            capture = new Handler(captureThread.getLooper());
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { main.post(() -> halt("Izin berbagi layar dihentikan oleh Android.")); }
                @Override public void onCapturedContentResize(int w, int h) {
                    if (!ended && streaming && w > 0 && h > 0) {
                        capturedWidth = w;
                        capturedHeight = h;
                        fullDisplay = matchesDisplay(w, h);
                    }
                }
            }, capture);
            setStatus("Menyiapkan koneksi terenkripsi…");
            new Thread(this::serve, "iing-host").start();
        } catch (RuntimeException failure) {
            halt("Izin berbagi layar gagal. Mulai sesi baru.");
        }
        return START_NOT_STICKY;
    }

    private void serve() {
        try {
            Tls.Host identity = Tls.host();
            SSLServerSocket server = (SSLServerSocket) identity.context.getServerSocketFactory().createServerSocket(Wire.PORT);
            server.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            server.setSoTimeout(1000);
            synchronized (sockets) {
                if (ended) { server.close(); return; }
                listener = server;
            }
            fingerprint = identity.fingerprint;
            pin = String.format(Locale.ROOT, "%08d", new SecureRandom().nextInt(100_000_000));
            long deadline = SystemClock.elapsedRealtime() + PIN_WINDOW_MS;
            main.post(() -> {
                if (!ended) {
                    advertise();
                    setStatus("Siap dipasangkan. PIN berlaku 2 menit.");
                }
            });
            for (int failures = 0; failures < 5 && !ended && SystemClock.elapsedRealtime() < deadline;) {
                SSLSocket candidate;
                try { candidate = (SSLSocket) server.accept(); }
                catch (java.net.SocketTimeoutException waiting) { continue; }
                synchronized (sockets) {
                    if (ended) { candidate.close(); break; }
                    peer = candidate;
                }
                try (SSLSocket socket = candidate) {
                    socket.setSoTimeout(5000);
                    socket.startHandshake();
                    DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                    DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                    byte[] hello = new byte[Wire.VERSION.length()];
                    in.readFully(hello);
                    byte[] submitted = new byte[8];
                    in.readFully(submitted);
                    if (SystemClock.elapsedRealtime() >= deadline
                            || !Wire.VERSION.equals(new String(hello, StandardCharsets.US_ASCII))
                            || !Wire.samePin(new String(submitted, StandardCharsets.US_ASCII), pin)) {
                        out.writeByte(0);
                        out.flush();
                        failures++;
                        continue;
                    }
                    pin = "";
                    if (!awaitApproval(socket, out)) {
                        main.post(() -> halt("Permintaan sesi ditolak atau kedaluwarsa."));
                        return;
                    }
                    server.close();
                    socket.setSoTimeout(15_000);
                    stream(socket, in, out);
                    return;
                } catch (IOException failure) {
                    if (approved) throw failure;
                    failures++;
                } finally {
                    synchronized (sockets) { if (peer == candidate) peer = null; }
                }
            }
            main.post(() -> halt("PIN kedaluwarsa atau batas percobaan tercapai."));
        } catch (Exception failure) {
            main.post(() -> halt(streaming ? "Koneksi sesi berakhir." : "Gagal membuka sesi lokal. Coba mulai kembali."));
        }
    }

    private boolean awaitApproval(SSLSocket socket, DataOutputStream out) throws IOException, InterruptedException {
        CountDownLatch waiting = new CountDownLatch(1);
        approval = waiting;
        InetAddress address = socket.getInetAddress();
        requester = address.getHostAddress();
        main.post(() -> {
            if (!ended) setStatus("Permintaan sesi masuk. Buka aplikasi untuk meninjau.");
        });
        boolean accepted = waiting.await(45, TimeUnit.SECONDS) && approved && !ended;
        requester = null;
        approval = null;
        out.writeByte(accepted ? (inputEnabled ? 2 : 1) : 0);
        out.flush();
        return accepted;
    }

    private void stream(SSLSocket socket, DataInputStream in, DataOutputStream out) throws IOException {
        streaming = true;
        main.post(() -> {
            if (!ended) {
                unadvertise();
                main.postDelayed(endAtLimit, SESSION_LIMIT_MS);
                setStatus(inputEnabled ? "Sesi aktif · layar dan kontrol" : "Sesi aktif · hanya layar");
            }
        });
        capture.post(() -> {
            if (!ended) {
                try {
                    configureCapture(out);
                    sendStatus(out);
                } catch (Exception failure) {
                    main.post(() -> halt("Pengambilan layar gagal."));
                }
            }
        });
        while (!ended && !socket.isClosed()) {
            Wire.receive(in, true, (type, bytes) -> {
                if (type != Wire.INPUT || !inputEnabled || bytes.length < 5) return;
                long now = SystemClock.elapsedRealtime();
                if (now - lastRemoteCommand < 80) return;
                lastRemoteCommand = now;
                ByteBuffer packet = ByteBuffer.wrap(bytes);
                int geometry = packet.getInt();
                String command = new String(bytes, 4, bytes.length - 4, StandardCharsets.UTF_8);
                if (!Wire.isControl(command)) return;
                main.post(() -> {
                    RemoteInput controller = RemoteInput.instance;
                    if (controller != null) controller.accept(this, geometry, command);
                });
            });
        }
    }

    private DisplayMetrics metrics() {
        DisplayMetrics metrics = new DisplayMetrics();
        getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
        return metrics;
    }

    private boolean matchesDisplay(int w, int h) {
        DisplayMetrics metrics = metrics();
        return w == metrics.widthPixels && h == metrics.heightPixels;
    }

    private void configureCapture(DataOutputStream out) {
        DisplayMetrics metrics = metrics();
        int orientation = getSystemService(WindowManager.class).getDefaultDisplay().getRotation();
        if (orientation != displayRotation && Build.VERSION.SDK_INT >= 34
                && capturedWidth > 0 && !matchesDisplay(capturedWidth, capturedHeight)) {
            // Keep control suspended until Android reports the new full-screen dimensions.
            fullDisplay = false;
        }
        int sourceW = capturedWidth > 0 ? capturedWidth : metrics.widthPixels;
        int sourceH = capturedHeight > 0 ? capturedHeight : metrics.heightPixels;
        boolean resized = orientation != displayRotation;
        displayRotation = orientation;
        fullDisplay = Build.VERSION.SDK_INT < 34 || (capturedWidth > 0 && matchesDisplay(sourceW, sourceH));
        double scale = Math.min(1.0, 960.0 / Math.max(sourceW, sourceH));
        int nextW = Math.max(1, (int)Math.round(sourceW * scale));
        int nextH = Math.max(1, (int)Math.round(sourceH * scale));
        if (reader != null && width == nextW && height == nextH && !resized) return;
        width = nextW;
        height = nextH;
        rotationId++;
        ImageReader next = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        if (display == null) {
            display = projection.createVirtualDisplay("IING-STD share", width, height, metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, next.getSurface(), null, capture);
        } else {
            display.resize(width, height, metrics.densityDpi);
            display.setSurface(next.getSurface());
        }
        if (reader != null) reader.close();
        if (bitmap != null) bitmap.recycle();
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        pixels = ByteBuffer.allocate(width * height * 4);
        reader = next;
        next.setOnImageAvailableListener(source -> frame(source, out), capture);
    }

    private void frame(ImageReader source, DataOutputStream out) {
        if (ended || source != reader) return;
        try (Image image = source.acquireLatestImage()) {
            if (image == null || SystemClock.elapsedRealtime() - lastFrame < 120) return;
            lastFrame = SystemClock.elapsedRealtime();
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer original = plane.getBuffer();
            if (plane.getPixelStride() != 4) return;
            pixels.clear();
            int bytes = width * 4;
            int limit = original.limit();
            for (int y = 0; y < height; y++) {
                int start = y * plane.getRowStride();
                if (start + bytes > limit) return;
                original.limit(limit);
                original.position(start);
                original.limit(start + bytes);
                pixels.put(original);
            }
            pixels.flip();
            bitmap.copyPixelsFromBuffer(pixels);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream(64 * 1024);
            DataOutputStream header = new DataOutputStream(encoded);
            header.writeInt(rotationId);
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 55, encoded) && encoded.size() <= Wire.MAX_FRAME)
                Wire.write(out, Wire.FRAME, encoded.toByteArray());
        } catch (IOException | RuntimeException error) {
            main.post(() -> halt("Streaming berhenti."));
        }
    }

    private void sendStatus(DataOutputStream out) {
        if (ended) return;
        try {
            int rotation = getSystemService(WindowManager.class).getDefaultDisplay().getRotation();
            if (rotation != displayRotation && Build.VERSION.SDK_INT < 34) {
                capturedWidth = capturedHeight = 0;
                configureCapture(out);
            } else if (Build.VERSION.SDK_INT >= 34) configureCapture(out);
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            String status = "Baterai dan suhu tidak tersedia";
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int total = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
                int temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                status = (level >= 0 && total > 0 ? "Baterai " + Math.round(level * 100f / total) + "%" : "Baterai —");
                status += temp == Integer.MIN_VALUE ? "   ·   Suhu —"
                        : String.format(new Locale("id", "ID"), "   ·   Suhu baterai %.1f °C", temp / 10f);
            }
            Wire.text(out, Wire.STATUS, status);
            capture.postDelayed(() -> sendStatus(out), 3000);
        } catch (IOException | RuntimeException error) {
            main.post(() -> halt("Koneksi sesi berakhir."));
        }
    }

    private void advertise() {
        NsdManager nsd = getSystemService(NsdManager.class);
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("IING-STD Remote " + Build.MODEL);
        info.setServiceType(Wire.TYPE);
        info.setPort(Wire.PORT);
        advertisement = new NsdManager.RegistrationListener() {
            public void onRegistrationFailed(NsdServiceInfo i, int error) {}
            public void onUnregistrationFailed(NsdServiceInfo i, int error) {}
            public void onServiceRegistered(NsdServiceInfo i) {}
            public void onServiceUnregistered(NsdServiceInfo i) {}
        };
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, advertisement); }
        catch (RuntimeException unsupported) { advertisement = null; }
    }

    private void unadvertise() {
        if (advertisement == null) return;
        try { getSystemService(NsdManager.class).unregisterService(advertisement); }
        catch (RuntimeException ignored) {}
        advertisement = null;
    }

    private Notification notification(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Berbagi layar aktif", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, ShareService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("IING-STD Remote Control").setContentText(message)
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Hentikan", stop).build()).build();
    }

    private void setStatus(String message) {
        if (ended) return;
        lastStatus = message;
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(message));
    }

    private void halt(String message) {
        if (ended) return;
        ended = true;
        lastStatus = message;
        streaming = inputEnabled = false;
        pin = requester = null;
        if (approval != null) approval.countDown();
        unadvertise();
        main.removeCallbacks(endAtLimit);
        if (screenReceiverRegistered) {
            unregisterReceiver(screenOff);
            screenReceiverRegistered = false;
        }
        synchronized (sockets) {
            try { if (peer != null) peer.close(); } catch (IOException ignored) {}
            try { if (listener != null) listener.close(); } catch (IOException ignored) {}
        }
        if (capture != null) capture.post(() -> {
            if (display != null) display.release();
            if (reader != null) reader.close();
            if (bitmap != null) bitmap.recycle();
            if (projection != null) projection.stop();
            captureThread.quitSafely();
        });
        else if (projection != null) projection.stop();
        if (current == this) current = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        halt("Sesi dihentikan.");
        super.onDestroy();
    }
}
