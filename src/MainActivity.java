package id.datakamera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.hardware.camera2.*;
import android.os.Build;
import android.os.Bundle;
import android.widget.*;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private String report = "";
    private TextView view;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        Button scan = new Button(this);
        scan.setText("Pindai semua kamera");
        scan.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.CAMERA}, 1));
        Button save = new Button(this);
        save.setText("Simpan ke file");
        save.setOnClickListener(v -> {
            if (report.isEmpty()) { view.setText("Pindai dulu."); return; }
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "data_kamera.json"), 2);
        });
        view = new TextView(this);
        view.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);
        root.addView(scan);
        root.addView(save);
        Button uji = new Button(this);
        uji.setText("Uji foto ID 0-4");
        uji.setOnClickListener(v -> {
            if (checkSelfPermission(Manifest.permission.CAMERA) != 0) { view.setText("Tekan Pindai dulu dan izinkan kamera."); return; }
            new UjiFoto(this, view, uji).start();
        });
        root.addView(uji);
        root.addView(scroll);
        setContentView(root);
    }

    // Tetap memindai walau izin ditolak; hanya sebagian data yang tersembunyi.
    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        try {
            report = scanAll().toString(2);
            view.setText(report.length() > 20000 ? report.substring(0, 20000) + "\n... (lengkap di file)" : report);
        } catch (Exception e) {
            view.setText("Gagal: " + e);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != 2 || res != RESULT_OK || data == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
            out.write(report.getBytes("UTF-8"));
            Toast.makeText(this, "Tersimpan", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            view.setText("Gagal menyimpan: " + e);
        }
    }

    private JSONObject scanAll() throws Exception {
        CameraManager m = (CameraManager) getSystemService(CAMERA_SERVICE);
        Set<String> listed = new LinkedHashSet<>(Arrays.asList(m.getCameraIdList()));
        Set<String> ids = new LinkedHashSet<>(listed);
        for (int i = 0; i < 128; i++) ids.add(String.valueOf(i)); // coba ID tersembunyi
        JSONObject cams = new JSONObject();
        Deque<String> queue = new ArrayDeque<>(ids);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (cams.has(id)) continue;
            try {
                CameraCharacteristics c = m.getCameraCharacteristics(id);
                JSONObject o = new JSONObject();
                o.put("terdaftar_resmi", listed.contains(id));
                for (CameraCharacteristics.Key<?> k : c.getKeys()) {
                    try { o.put(k.getName(), convert(c.get(k))); }
                    catch (Exception e) { o.put(k.getName(), "tidak terbaca: " + e); }
                }
                JSONArray req = new JSONArray();
                for (CaptureRequest.Key<?> k : c.getAvailableCaptureRequestKeys()) req.put(k.getName());
                o.put("kunci_capture_request", req);
                JSONArray res = new JSONArray();
                for (CaptureResult.Key<?> k : c.getAvailableCaptureResultKeys()) res.put(k.getName());
                o.put("kunci_capture_result", res);
                if (Build.VERSION.SDK_INT >= 31) {
                    try { o.put("extensions", convert(m.getCameraExtensionCharacteristics(id).getSupportedExtensions())); }
                    catch (Exception e) { o.put("extensions", "tidak terbaca"); }
                }
                cams.put(id, o);
                queue.addAll(c.getPhysicalCameraIds());
            } catch (Exception ignored) { } // ID tidak ada atau ditutup
        }
        return new JSONObject()
            .put("perangkat", Build.MANUFACTURER + " " + Build.MODEL)
            .put("android", Build.VERSION.RELEASE)
            .put("chip", Build.HARDWARE)
            .put("kamera", cams);
    }

    private Object convert(Object v) throws JSONException {
        if (v == null) return JSONObject.NULL;
        JSONArray a = new JSONArray();
        if (v.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(v); i++) a.put(convert(Array.get(v, i)));
            return a;
        }
        if (v instanceof Collection) {
            for (Object x : (Collection<?>) v) a.put(convert(x));
            return a;
        }
        if (v instanceof Integer || v instanceof Long || v instanceof Boolean) return v;
        return v.toString();
    }
}
