package com.nasposter.tv;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Shows what the app detected about this TV at startup: display, memory, CPU and every decoder. */
public final class DeviceInfoActivity extends Activity {

    private LinearLayout col;
    private float density;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        density = getResources().getDisplayMetrics().density;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getResources().getColor(R.color.bg));
        scroll.setFocusable(true);      // lets the remote scroll the page with up/down
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(40);
        col.setPadding(p, dp(24), p, dp(30));
        scroll.addView(col);
        setContentView(scroll);

        DeviceCaps d = DeviceCaps.get(this);
        heading(getString(R.string.device_title), 26);

        section(getString(R.string.device_section_tv));
        row(getString(R.string.device_model), d.manufacturer + " " + d.model);
        row(getString(R.string.device_android), d.androidVersion + " (API " + d.sdk + ")");
        row(getString(R.string.device_chip), (d.cpuName != null ? d.cpuName + " · " : "") + d.hardware);
        row(getString(R.string.device_cpu), d.cores + " × " + d.cpuAbi);
        row(getString(R.string.device_ram), d.ramText() + "  (" + getString(R.string.device_app_heap, d.memoryClassMb) + ")");
        row(getString(R.string.device_display), d.displayText());

        section(getString(R.string.device_section_formats));
        for (String[] f : d.keyFormats(this)) {
            TextView v = row(f[0], f[1]);
            v.setTextColor(getResources().getColor("1".equals(f[2]) ? R.color.ok : R.color.bad));
        }

        section(getString(R.string.device_section_decoders));
        List<String[]> rows = d.codecRows(this);
        for (String[] r : rows) {
            row(r[0], r[1]);
            TextView names = text(r[2], 12, R.color.text_secondary);
            names.setPadding(dp(200), 0, 0, dp(6));
            col.addView(names);
        }
    }

    private void heading(String s, int sp) {
        TextView t = text(s, sp, R.color.text_primary);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
    }

    private void section(String s) {
        TextView t = text(s, 18, R.color.accent);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(6));
        col.addView(t);
    }

    private TextView row(String label, String value) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = text(label, 15, R.color.text_secondary);
        l.setLayoutParams(new LinearLayout.LayoutParams(dp(200), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView v = text(value, 15, R.color.text_primary);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        r.addView(l);
        r.addView(v);
        r.setPadding(0, dp(3), 0, dp(3));
        col.addView(r);
        return v;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(getResources().getColor(color));
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
