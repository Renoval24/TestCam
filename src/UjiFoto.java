package id.datakamera;

import android.app.Activity;
import android.content.ContentValues;
import android.graphics.ImageFormat;
import android.hardware.camera2.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.*;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.*;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

class UjiFoto {
    private final Activity a;
    private final TextView view;
    private final Button button;
    private Handler h;
    private CameraManager m;

    UjiFoto(Activity a, TextView view, Button button) {
        this.a = a; this.view = view; this.button = button;
    }

    void start() {
        button.setEnabled(false);
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view.setText("Sandarkan HP, arahkan ke objek terang, jangan keluar aplikasi.\n");
        new Thread(this::run).start();
    }

    private void log(String s) { a.runOnUiThread(() -> view.append(s + "\n")); }

    private void run() {
        HandlerThread t = new HandlerThread("kamera");
        t.start();
        h = new Handler(t.getLooper());
        m = (CameraManager) a.getSystemService(Activity.CAMERA_SERVICE);
        try {
            JSONObject report = new JSONObject();
            if (Build.VERSION.SDK_INT >= 30) report.put("kamera_bersamaan", m.getConcurrentCameraIds().toString());
            Uri out = create("hasil_uji_" + System.currentTimeMillis() + ".json", "application/json",
                    "Download/DataKamera", MediaStore.Downloads.EXTERNAL_CONTENT_URI);
            for (String id : new String[]{"0", "1", "2", "3", "4"}) {
                JSONObject cam = new JSONObject();
                report.put(id, cam);
                try {
                    CameraCharacteristics c = m.getCameraCharacteristics(id);
                    cam.put("id_fisik", c.getPhysicalCameraIds().toString());
                    List<Object[]> tests = new ArrayList<>();
                    // nama, format, jumlah, zoom, shutter (ns), ISO
                    tests.add(new Object[]{"jpeg", ImageFormat.JPEG, 1, 0f, 0L, 0});
                    tests.add(new Object[]{"raw", ImageFormat.RAW_SENSOR, 1, 0f, 0L, 0});
                    tests.add(new Object[]{"burst8", ImageFormat.YUV_420_888, 8, 0f, 0L, 0});
                    tests.add(new Object[]{"manual", ImageFormat.JPEG, 1, 0f, 10000000L, 200});
                    tests.add(new Object[]{"shutter1s", ImageFormat.JPEG, 1, 0f, 1000000000L, 100});
                    tests.add(new Object[]{"shutter30s", ImageFormat.JPEG, 1, 0f, 30000000000L, 50});
                    if (Build.VERSION.SDK_INT >= 30) {
                        Range<Float> z = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                        if (z != null && z.getLower() < 1f)
                            for (float v : new float[]{z.getLower(), 2f, 5f})
                                tests.add(new Object[]{"zoom" + v, ImageFormat.JPEG, 1, v, 0L, 0});
                    }
                    // nama, lebar, tinggi, fps
                    tests.add(new Object[]{"video1080p30", 1920, 1080, 30});
                    tests.add(new Object[]{"video1080p60", 1920, 1080, 60});
                    tests.add(new Object[]{"video4k30", 3840, 2160, 30});

                    for (Object[] x : tests) {
                        String name = (String) x[0];
                        JSONObject r = new JSONObject();
                        cam.put(name, r);
                        log("ID " + id + " " + name + "...");
                        try {
                            if (x.length == 4)
                                video(id, c, r, name, (Integer) x[1], (Integer) x[2], (Integer) x[3]);
                            else
                                photo(id, c, r, name, (Integer) x[1], (Integer) x[2], (Float) x[3], (Long) x[4], (Integer) x[5]);
                            r.put("status", "BERHASIL");
                        } catch (Exception e) { r.put("status", "GAGAL: " + e); }
                        log("  " + r.getString("status"));
                        write(out, report.toString(2).getBytes("UTF-8"));
                    }
                } catch (Exception e) { cam.put("error", e.toString()); log("ID " + id + ": " + e); }
            }
            write(out, report.toString(2).getBytes("UTF-8"));
            log("SELESAI. Laporan ada di Download/DataKamera");
        } catch (Exception e) { log("Gagal: " + e); }
        t.quitSafely();
        a.runOnUiThread(() -> button.setEnabled(true));
    }

    private Object take(BlockingQueue<Object> q, long seconds) throws Exception {
        Object o = q.poll(seconds, TimeUnit.SECONDS);
        if (o == null) throw new Exception("waktu habis");
        if (o instanceof String) throw new Exception((String) o);
        return o;
    }

    private CameraDevice open(String id) throws Exception {
        BlockingQueue<Object> q = new LinkedBlockingQueue<>();
        m.openCamera(id, new CameraDevice.StateCallback() {
            public void onOpened(CameraDevice d) { q.add(d); }
            public void onDisconnected(CameraDevice d) { d.close(); q.add("terputus"); }
            public void onError(CameraDevice d, int e) { d.close(); q.add("error kamera " + e); }
        }, h);
        return (CameraDevice) take(q, 15);
    }

    private CameraCaptureSession session(CameraDevice dev, Surface... surfaces) throws Exception {
        BlockingQueue<Object> q = new LinkedBlockingQueue<>();
        dev.createCaptureSession(Arrays.asList(surfaces), new CameraCaptureSession.StateCallback() {
            public void onConfigured(CameraCaptureSession s) { q.add(s); }
            public void onConfigureFailed(CameraCaptureSession s) { q.add("sesi ditolak"); }
        }, h);
        return (CameraCaptureSession) take(q, 15);
    }

    private void photo(String id, CameraCharacteristics c, JSONObject report, String name,
                       int format, int count, float zoom, long shutter, int iso) throws Exception {
        Size[] sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(format);
        if (sizes == null || sizes.length == 0) throw new Exception("format tidak didukung");
        Size best = sizes[0];
        for (Size s : sizes)
            if ((long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) best = s;
        report.put("ukuran", best.toString());
        long wait = 20 + shutter / 1000000000L * 4;

        BlockingQueue<Object> images = new LinkedBlockingQueue<>(), results = new LinkedBlockingQueue<>();
        ImageReader reader = ImageReader.newInstance(best.getWidth(), best.getHeight(), format, count + 2);
        ImageReader preview = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3);
        CameraDevice dev = null;
        try {
            reader.setOnImageAvailableListener(r -> images.add(r.acquireNextImage()), h);
            preview.setOnImageAvailableListener(r -> {
                Image i = r.acquireLatestImage();
                if (i != null) i.close();
            }, h);
            dev = open(id);
            CameraCaptureSession session = session(dev, preview.getSurface(), reader.getSurface());

            CaptureRequest.Builder p = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            p.addTarget(preview.getSurface());
            if (zoom > 0) p.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            session.setRepeatingRequest(p.build(), null, h);
            Thread.sleep(2000);

            CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(reader.getSurface());
            b.set(CaptureRequest.JPEG_ORIENTATION, c.get(CameraCharacteristics.SENSOR_ORIENTATION));
            if (zoom > 0) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            if (format == ImageFormat.RAW_SENSOR)
                b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, 1);
            if (shutter > 0) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter);
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, shutter);
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
            }
            long begin = SystemClock.elapsedRealtime();
            session.captureBurst(Collections.nCopies(count, b.build()), new CameraCaptureSession.CaptureCallback() {
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) { results.add(r); }
                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest q, CaptureFailure f) { results.add("jepretan gagal " + f.getReason()); }
            }, h);

            TotalCaptureResult first = null;
            for (int i = 0; i < count; i++) {
                TotalCaptureResult r = (TotalCaptureResult) take(results, wait);
                if (first == null) first = r;
            }
            JSONObject meta = new JSONObject();
            for (CaptureResult.Key<?> k : first.getKeys()) {
                if (k.getName().contains("lensShadingMap")) continue;
                try { meta.put(k.getName(), convert(first.get(k))); } catch (Exception e) { }
            }
            report.put("metadata", meta);
            for (int i = 0; i < count; i++) {
                try (Image img = (Image) take(images, wait)) {
                    if (i == 0) report.put("ms_gambar_pertama", SystemClock.elapsedRealtime() - begin);
                    if (i == count - 1) report.put("ms_semua", SystemClock.elapsedRealtime() - begin);
                    String file = "uji_id" + id + "_" + name + "_" + System.currentTimeMillis();
                    if (format == ImageFormat.JPEG) {
                        ByteBuffer buf = img.getPlanes()[0].getBuffer();
                        byte[] data = new byte[buf.remaining()];
                        buf.get(data);
                        write(create(file + ".jpg", "image/jpeg", "Pictures/DataKamera",
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI), data);
                    } else if (format == ImageFormat.RAW_SENSOR) {
                        Uri uri = create(file + ".dng", "image/x-adobe-dng", "Pictures/DataKamera",
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
                        try (DngCreator dng = new DngCreator(c, first);
                             OutputStream o = a.getContentResolver().openOutputStream(uri)) {
                            dng.writeImage(o, img);
                        }
                    }
                }
            }
        } finally {
            if (dev != null) dev.close();
            reader.close();
            preview.close();
        }
    }

    private void video(String id, CameraCharacteristics c, JSONObject report, String name,
                       int width, int height, int fps) throws Exception {
        Size size = new Size(width, height);
        Size[] sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(MediaRecorder.class);
        if (!Arrays.asList(sizes).contains(size)) throw new Exception("ukuran tidak didukung");
        Range<Integer> range = null;
        for (Range<Integer> r : c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES))
            if (r.getUpper() == fps && (range == null || r.getLower() > range.getLower())) range = r;
        if (range == null) throw new Exception("fps tidak didukung");

        Uri uri = create("uji_id" + id + "_" + name + "_" + System.currentTimeMillis() + ".mp4",
                "video/mp4", "Movies/DataKamera", MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
        MediaRecorder rec = new MediaRecorder();
        CameraDevice dev = null;
        try (ParcelFileDescriptor fd = a.getContentResolver().openFileDescriptor(uri, "rw")) {
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            rec.setOutputFile(fd.getFileDescriptor());
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
            rec.setVideoSize(width, height);
            rec.setVideoFrameRate(fps);
            rec.setVideoEncodingBitRate(width > 1920 ? 40000000 : 16000000);
            rec.setOrientationHint(c.get(CameraCharacteristics.SENSOR_ORIENTATION));
            rec.prepare();

            dev = open(id);
            CameraCaptureSession session = session(dev, rec.getSurface());
            CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            b.addTarget(rec.getSurface());
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range);
            final int[] frames = {0};
            rec.start();
            long begin = SystemClock.elapsedRealtime();
            session.setRepeatingRequest(b.build(), new CameraCaptureSession.CaptureCallback() {
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) { frames[0]++; }
            }, h);
            Thread.sleep(5000);
            session.stopRepeating();
            double seconds = (SystemClock.elapsedRealtime() - begin) / 1000.0;
            rec.stop();
            report.put("fps_terukur", Math.round(frames[0] / seconds * 10) / 10.0);
        } finally {
            if (dev != null) dev.close();
            rec.release();
        }
    }

    private Uri create(String name, String mime, String folder, Uri base) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        return a.getContentResolver().insert(base, v);
    }

    private void write(Uri uri, byte[] data) throws Exception {
        try (OutputStream o = a.getContentResolver().openOutputStream(uri, "wt")) { o.write(data); }
    }

    private Object convert(Object v) {
        if (v == null) return JSONObject.NULL;
        if (v.getClass().isArray()) {
            JSONArray list = new JSONArray();
            for (int i = 0; i < Math.min(Array.getLength(v), 128); i++) list.put(convert(Array.get(v, i)));
            return list;
        }
        String s = v.toString();
        return s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
