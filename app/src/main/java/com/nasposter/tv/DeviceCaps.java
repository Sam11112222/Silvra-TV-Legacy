package com.nasposter.tv;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Point;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Reads the TV's hardware once at startup: display, memory, CPU, and every media decoder it exposes. */
public final class DeviceCaps {

    private static final String TAG = "DeviceCaps";
    private static DeviceCaps instance;

    public final CodecRules.DeviceProfile profile = new CodecRules.DeviceProfile();
    public String model;
    public String manufacturer;
    public String hardware;
    public String androidVersion;
    public int sdk;
    public String cpuAbi;
    public String cpuName;
    public int cores;
    public long totalRamBytes;
    public int memoryClassMb;
    public int displayWidth;
    public int displayHeight;
    public float refreshRate;
    public int densityDpi;

    public static synchronized DeviceCaps get(Context c) {
        if (instance == null) instance = detect(c.getApplicationContext());
        return instance;
    }

    @SuppressWarnings("deprecation")
    private static DeviceCaps detect(Context c) {
        DeviceCaps d = new DeviceCaps();
        d.model = Build.MODEL;
        d.manufacturer = Build.MANUFACTURER;
        d.hardware = Build.HARDWARE;
        d.androidVersion = Build.VERSION.RELEASE;
        d.sdk = Build.VERSION.SDK_INT;
        d.cpuAbi = Build.CPU_ABI;
        d.cores = Runtime.getRuntime().availableProcessors();
        d.cpuName = readCpuName();

        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        d.totalRamBytes = mi.totalMem;
        d.memoryClassMb = am.getLargeMemoryClass();

        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        Display disp = wm.getDefaultDisplay();
        Point p = new Point();
        disp.getRealSize(p);
        d.displayWidth = Math.max(p.x, p.y);
        d.displayHeight = Math.min(p.x, p.y);
        d.refreshRate = disp.getRefreshRate();
        d.densityDpi = c.getResources().getDisplayMetrics().densityDpi;
        d.profile.displayWidth = d.displayWidth;
        d.profile.displayHeight = d.displayHeight;

        int count = MediaCodecList.getCodecCount();
        for (int i = 0; i < count; i++) {
            MediaCodecInfo info = MediaCodecList.getCodecInfoAt(i);
            if (info.isEncoder()) continue;
            String name = info.getName();
            for (String type : info.getSupportedTypes()) {
                int profileMask = 0;
                int maxLevel = 0;
                if (type.toLowerCase(Locale.ROOT).startsWith("video/")) {
                    try {
                        MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(type);
                        for (MediaCodecInfo.CodecProfileLevel pl : caps.profileLevels) {
                            profileMask |= pl.profile;
                            if (pl.level > maxLevel) maxLevel = pl.level;
                        }
                    } catch (RuntimeException e) {
                        // Some vendor codecs throw here; keep the decoder without level info.
                        Log.w(TAG, "caps failed for " + name + " " + type, e);
                    }
                }
                d.profile.add(new CodecRules.Decoder(name, type, isHardware(name), profileMask, maxLevel));
            }
        }
        return d;
    }

    /** Google's software codecs are "OMX.google.*" (and "c2.android.*" on newer Android). Everything else is the chip vendor's. */
    static boolean isHardware(String codecName) {
        String n = codecName.toLowerCase(Locale.ROOT);
        return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.startsWith("omx.ffmpeg.")
                || n.contains(".sw.") || n.endsWith(".sw"));
    }

    private static String readCpuName() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream("/proc/cpuinfo"), Charset.forName("UTF-8")))) {
            String line;
            String fallback = null;
            while ((line = r.readLine()) != null) {
                int c = line.indexOf(':');
                if (c < 0) continue;
                String k = line.substring(0, c).trim();
                String v = line.substring(c + 1).trim();
                if (k.equalsIgnoreCase("Hardware") && !v.isEmpty()) return v;
                if ((k.equalsIgnoreCase("Processor") || k.equalsIgnoreCase("model name")) && fallback == null && !v.matches("\\d+")) fallback = v;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------- summaries for the UI

    public String displayText() {
        return String.format(Locale.ROOT, "%d x %d @ %.0f Hz (%d dpi)", displayWidth, displayHeight, refreshRate, densityDpi);
    }

    public String ramText() {
        return String.format(Locale.ROOT, "%.1f GB", totalRamBytes / 1073741824.0);
    }

    /** One line per codec family: "H.264  hardware, up to 1920x1080 (level 4.1)". */
    public List<String[]> codecRows(Context c) {
        Map<String, String[]> rows = new TreeMap<>();
        for (Map.Entry<String, List<CodecRules.Decoder>> e : profile.decoders.entrySet()) {
            String mime = e.getKey();
            boolean hw = false;
            int level = 0;
            int mask = 0;
            StringBuilder names = new StringBuilder();
            for (CodecRules.Decoder d : e.getValue()) {
                hw |= d.hardware;
                level = Math.max(level, d.maxLevel);
                mask |= d.profileMask;
                if (names.length() > 0) names.append(", ");
                names.append(d.name);
            }
            StringBuilder detail = new StringBuilder(c.getString(hw ? R.string.caps_hw : R.string.caps_sw));
            if ("video/avc".equals(mime) && level > 0) {
                detail.append(", ").append(c.getString(R.string.caps_up_to,
                        CodecRules.frameForMbs(CodecRules.avcMaxFrameMbs(level)),
                        CodecRules.levelText(mime, CodecRules.avcLevelIdc(level))));
                if ((mask & CodecRules.AVC_PROFILE_HIGH10) != 0) detail.append(", 10-bit");
            } else if ("video/hevc".equals(mime) && level > 0) {
                detail.append(", ").append(c.getString(R.string.caps_up_to,
                        CodecRules.frameForMbs(CodecRules.hevcMaxLumaPs(level) / 256),
                        CodecRules.levelText(mime, CodecRules.hevcLevelIdc(level))));
                if ((mask & (CodecRules.HEVC_PROFILE_MAIN10 | CodecRules.HEVC_PROFILE_MAIN10_HDR10)) != 0) detail.append(", 10-bit");
            }
            String sortKey = (mime.startsWith("video/") ? "0" : "1") + CodecRules.codecName(mime);
            rows.put(sortKey, new String[]{CodecRules.codecName(mime), detail.toString(), names.toString()});
        }
        return new ArrayList<>(rows.values());
    }

    /** Short "can play" summary for the important formats, shown on the device screen. */
    public List<String[]> keyFormats(Context c) {
        String[][] formats = {
                {"video/avc", "H.264"}, {"video/hevc", "H.265/HEVC"}, {"video/x-vnd.on2.vp9", "VP9"},
                {"video/mpeg2", "MPEG-2"}, {"audio/mp4a-latm", "AAC"}, {"audio/mpeg", "MP3"},
                {"audio/ac3", "Dolby AC3"}, {"audio/eac3", "Dolby E-AC3"}, {"audio/vnd.dts", "DTS"},
                {"audio/true-hd", "Dolby TrueHD"}, {"audio/flac", "FLAC"},
        };
        List<String[]> out = new ArrayList<>();
        for (String[] f : formats) {
            String state;
            if (!profile.has(f[0])) state = c.getString(R.string.caps_no);
            else if (profile.hasHardware(f[0])) state = c.getString(R.string.caps_yes_hw);
            else state = c.getString(R.string.caps_yes_sw);
            out.add(new String[]{f[1], state, profile.has(f[0]) ? "1" : "0"});
        }
        return out;
    }
}
