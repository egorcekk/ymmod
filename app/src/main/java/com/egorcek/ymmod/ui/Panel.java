package com.egorcek.ymmod.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.egorcek.ymmod.BuildConfig;
import com.egorcek.ymmod.Config;
import com.egorcek.ymmod.Log;
import com.egorcek.ymmod.dl.Downloader;

/**
 * Плавающая панель. Отдельной Activity нет — модуль вшит в APK Яндекс Музыки,
 * поэтому рисуем поверх decor view.
 */
public final class Panel {

    private static final String TAG = "ymmod";
    private static final int ACCENT = 0xFFFFDB00;
    private static final int BG = 0xF2141418;
    private static final int TEXT = 0xFFF2F2F2;
    private static final int MUTED = 0xFF9A9A9A;

    private static final Handler UI = new Handler(Looper.getMainLooper());

    private Panel() {
    }

    public static void attach(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)) return;
            final ViewGroup root = (ViewGroup) decor;
            if (root.findViewWithTag(TAG + "-fab") != null) return;

            activity.runOnUiThread(() -> {
                try {
                    root.addView(fab(activity, root));
                } catch (Throwable t) {
                    Log.e("fab", t);
                }
            });
        } catch (Throwable t) {
            Log.e("attach", t);
        }
    }

    // -------------------------------------------------------------------- fab

    private static View fab(Activity a, ViewGroup root) {
        TextView fab = new TextView(a);
        fab.setTag(TAG + "-fab");
        fab.setText("YM");
        fab.setTextColor(Color.BLACK);
        fab.setTextSize(13);
        fab.setTypeface(fab.getTypeface(), android.graphics.Typeface.BOLD);
        fab.setGravity(Gravity.CENTER);
        fab.setBackground(round(ACCENT, dp(a, 22), 0));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(a, 44), dp(a, 44));
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = dp(a, 120);
        lp.rightMargin = dp(a, 8);
        fab.setLayoutParams(lp);

        fab.setOnClickListener(v -> {
            View existing = root.findViewWithTag(TAG + "-panel");
            if (existing != null) {
                root.removeView(existing);
                return;
            }
            try {
                root.addView(panel(a, root));
            } catch (Throwable t) {
                Log.e("panel show", t);
            }
        });
        return fab;
    }

    // ------------------------------------------------------------------ panel

    private static View panel(Activity a, ViewGroup root) {
        ScrollView scroll = new ScrollView(a);
        scroll.setTag(TAG + "-panel");
        scroll.setBackground(round(BG, dp(a, 18), 0));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(a, 310), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        scroll.setLayoutParams(lp);
        scroll.setElevation(dp(a, 12));

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 14));
        scroll.addView(box, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // header
        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titles = new LinearLayout(a);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(a, "Yandex Music Mod", 17, TEXT);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        TextView sub = text(a, "by egorcek · v" + BuildConfig.VERSION_NAME, 11, MUTED);
        titles.addView(title);
        titles.addView(sub);

        TextView close = text(a, "✕", 16, MUTED);
        close.setPadding(dp(a, 10), dp(a, 4), dp(a, 4), dp(a, 4));
        close.setOnClickListener(v -> root.removeView(scroll));

        LinearLayout.LayoutParams titlesLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(titles, titlesLp);
        header.addView(close);
        box.addView(header);

        box.addView(divider(a));

        // toggles
        box.addView(toggle(a, "Плюс-подписка", Config.PLUS));
        box.addView(toggle(a, "Убрать рекламу и промо", Config.NO_ADS));
        box.addView(toggle(a, "Всегда lossless", Config.BEST_QUALITY));

        box.addView(divider(a));

        TextView dlTitle = text(a, "Скачать", 13, MUTED);
        dlTitle.setPadding(0, dp(a, 6), 0, dp(a, 6));
        box.addView(dlTitle);

        EditText link = new EditText(a);
        link.setHint("ссылка: трек / альбом / плейлист / артист");
        link.setHintTextColor(MUTED);
        link.setTextColor(TEXT);
        link.setTextSize(12);
        link.setSingleLine(true);
        link.setInputType(InputType.TYPE_CLASS_TEXT);
        link.setBackground(round(0xFF1F1F24, dp(a, 10), 0));
        link.setPadding(dp(a, 10), dp(a, 8), dp(a, 10), dp(a, 8));
        box.addView(link);

        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(a, 8), 0, 0);

        CheckBox flac = new CheckBox(a);
        flac.setText("FLAC");
        flac.setTextColor(TEXT);
        flac.setTextSize(12);
        flac.setChecked(true);

        TextView status = text(a, "", 11, MUTED);
        status.setPadding(dp(a, 8), 0, 0, 0);

        row.addView(flac);
        row.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row);

        Button go = new Button(a);
        go.setText("Скачать");
        go.setTextColor(Color.BLACK);
        go.setTextSize(13);
        go.setAllCaps(false);
        go.setBackground(round(ACCENT, dp(a, 12), 0));
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 44));
        goLp.topMargin = dp(a, 10);
        go.setLayoutParams(goLp);

        go.setOnClickListener(v -> {
            String value = link.getText().toString().trim();
            boolean wantFlac = flac.isChecked();
            go.setEnabled(false);
            go.setText("Работаю…");
            new Thread(() -> Downloader.run(a.getApplicationContext(), value, wantFlac,
                    (line, percent) -> UI.post(() -> {
                        status.setText(percent >= 0 ? line + " (" + percent + "%)" : line);
                        if (percent >= 100 || percent < 0) {
                            go.setEnabled(true);
                            go.setText("Скачать");
                        }
                    })), "ymmod-dl").start();
        });
        box.addView(go);

        TextView hint = text(a, "Папка: Music/YandexMod · теги и обложка вшиваются", 10, MUTED);
        hint.setPadding(0, dp(a, 10), 0, 0);
        box.addView(hint);

        return scroll;
    }

    // ---------------------------------------------------------------- widgets

    private static View toggle(Activity a, String label, String key) {
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(a, 6), 0, dp(a, 6));

        TextView t = text(a, label, 13, TEXT);
        Switch sw = new Switch(a);
        sw.setChecked(Config.get(key, true));
        sw.setOnCheckedChangeListener((b, checked) -> Config.set(key, checked));

        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sw);
        return row;
    }

    private static TextView text(Activity a, String s, int size, int color) {
        TextView v = new TextView(a);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    private static View divider(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(0xFF2A2A30);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 1));
        lp.topMargin = dp(a, 10);
        lp.bottomMargin = dp(a, 6);
        v.setLayoutParams(lp);
        return v;
    }

    private static GradientDrawable round(int color, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        if (stroke != 0) d.setStroke(1, stroke);
        return d;
    }

    private static int dp(Activity a, int value) {
        return (int) (value * a.getResources().getDisplayMetrics().density + 0.5f);
    }
}
