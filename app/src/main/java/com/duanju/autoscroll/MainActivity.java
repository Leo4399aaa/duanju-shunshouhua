package com.duanju.autoscroll;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** One page, no SDKs, no network, no account. */
public class MainActivity extends Activity {

    private TextView statusText;
    private TextView actionText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private View buildUi() {
        int pad = dp(20);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("短剧顺手滑");
        title.setTextSize(24);
        title.setTextColor(Color.parseColor("#111111"));
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("红果短剧广告自动上滑 · 免费开源 · 无后台无轮询");
        subtitle.setTextSize(13);
        subtitle.setTextColor(Color.parseColor("#666666"));
        subtitle.setPadding(0, dp(4), 0, pad);
        root.addView(subtitle);

        statusText = new TextView(this);
        statusText.setTextSize(15);
        root.addView(statusText);

        Button openAccessibility = new Button(this);
        openAccessibility.setText("去开启无障碍服务");
        openAccessibility.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) {
                }
            }
        });
        root.addView(openAccessibility);

        actionText = new TextView(this);
        actionText.setTextSize(13);
        actionText.setTextColor(Color.parseColor("#666666"));
        actionText.setPadding(0, dp(6), 0, pad);
        root.addView(actionText);

        LinearLayout switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        switchRow.setPadding(0, 0, 0, dp(4));

        TextView switchLabel = new TextView(this);
        switchLabel.setText("总开关");
        switchLabel.setTextSize(17);
        switchRow.addView(switchLabel,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch master = new Switch(this);
        master.setChecked(Prefs.isEnabled(this));
        master.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                Prefs.setEnabled(MainActivity.this, isChecked);
                AutoScrollTileService.requestUpdate(MainActivity.this);
            }
        });
        switchRow.addView(master);
        root.addView(switchRow);

        TextView hint = new TextView(this);
        hint.setText("关闭后所有应用都不再自动滑动，通知栏快捷磁贴同步生效。");
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#888888"));
        hint.setPadding(0, 0, 0, pad);
        root.addView(hint);

        TextView whitelistTitle = new TextView(this);
        whitelistTitle.setText("应用白名单（仅勾选的应用内生效）");
        whitelistTitle.setTextSize(15);
        whitelistTitle.setTextColor(Color.parseColor("#111111"));
        whitelistTitle.setPadding(0, 0, 0, dp(6));
        root.addView(whitelistTitle);

        addWhitelist(root);

        TextView rule = new TextView(this);
        rule.setText("识别规则：\n"
                + "· 出现「广告」标签或「上滑继续观看」提示：立即上滑跳过\n"
                + "· 出现「X秒后可继续上滑」倒计时：等倒计时结束后上滑，未跳过会再补滑一次\n"
                + "· 出现「跳过 / 关闭广告 / 下一集 / 继续观看」按钮：自动点击\n"
                + "· 无以上提示时保持休眠，不打扰正常看剧");
        rule.setTextSize(12);
        rule.setTextColor(Color.parseColor("#888888"));
        rule.setPadding(0, dp(14), 0, 0);
        root.addView(rule);

        return scroll;
    }

    private void addWhitelist(LinearLayout root) {
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN);
        launcher.addCategory(Intent.CATEGORY_LAUNCHER);

        final LinkedHashMap<String, String> apps = new LinkedHashMap<>();
        List<ResolveInfo> resolved = pm.queryIntentActivities(launcher, 0);
        for (ResolveInfo info : resolved) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || apps.containsKey(pkg)) continue;
            CharSequence label = info.loadLabel(pm);
            apps.put(pkg, label == null ? pkg : label.toString());
        }
        if (!apps.containsKey(Prefs.DEFAULT_PACKAGE)) {
            apps.put(Prefs.DEFAULT_PACKAGE, "红果短剧");
        }

        List<String> packages = new ArrayList<>(apps.keySet());
        Collections.sort(packages, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                if (a.equals(Prefs.DEFAULT_PACKAGE)) return -1;
                if (b.equals(Prefs.DEFAULT_PACKAGE)) return 1;
                return apps.get(a).compareToIgnoreCase(apps.get(b));
            }
        });

        Set<String> selected = Prefs.getWhitelist(this);
        for (final String pkg : packages) {
            CheckBox box = new CheckBox(this);
            box.setText(apps.get(pkg) + "\n" + pkg);
            box.setTextSize(14);
            box.setChecked(selected.contains(pkg));
            box.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                    Set<String> current = new HashSet<>(Prefs.getWhitelist(MainActivity.this));
                    if (isChecked) {
                        current.add(pkg);
                    } else {
                        current.remove(pkg);
                    }
                    Prefs.setWhitelist(MainActivity.this, current);
                }
            });
            root.addView(box);
        }
    }

    private void refreshStatus() {
        boolean enabled = isAccessibilityEnabled();
        statusText.setText(enabled
                ? "无障碍服务：已开启"
                : "无障碍服务：未开启（需手动开启一次）");
        statusText.setTextColor(enabled
                ? Color.parseColor("#0A7D32")
                : Color.parseColor("#C62828"));
        actionText.setText("已自动执行 " + Prefs.getActionCount(this) + " 次滑动/点击");
    }

    private boolean isAccessibilityEnabled() {
        String enabled = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        String flattened = getPackageName() + "/" + AutoScrollService.class.getName();
        return enabled.contains(flattened)
                || enabled.contains(getPackageName() + "/.AutoScrollService");
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
