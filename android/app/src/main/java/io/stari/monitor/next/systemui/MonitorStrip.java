package io.stari.monitor.next.systemui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.stari.monitor.next.layout.DisplayProfiles;
import io.stari.monitor.next.protocol.Monitor;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Content-only renderer: consumes immutable configuration and samples, never performs I/O. */
final class MonitorStrip extends LinearLayout {
    private final Map<String, Cell> cells = new HashMap<>();
    private final Rect clipBounds = new Rect();
    private Monitor.Configuration config;
    private Monitor.DisplayProfile profile;
    private int color = 0xffffffff;

    MonitorStrip(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setClipChildren(false);
        setClipToPadding(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    void configure(Monitor.Configuration value, Monitor.DisplayProfile next) {
        if (value.equals(config) && next.equals(profile)) return;
        if (value.equals(config) && applyLayout(next)) return;
        config = value;
        profile = next;
        removeAllViews();
        cells.clear();
        Map<String, Monitor.Item> configuredItems = new HashMap<>();
        for (Monitor.Item item : value.getItemsList()) configuredItems.put(item.getId(), item);
        List<List<Monitor.ItemLayout>> rows = DisplayProfiles.displayRows(value, profile);
        for (int index = 0; index < rows.size(); index++) {
            Monitor.Row style = DisplayProfiles.rowStyle(profile, index);
            StripRow row = new StripRow(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            if (profile.getLegacySpacing()) row.setPadding(0, dp(1), 0, dp(1));
            positionRow(row, style);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (index > 0) rowParams.topMargin = dp(profile.getRowSpacingDp());
            addView(row, rowParams);
            for (Monitor.ItemLayout layout : rows.get(index)) {
                Monitor.Item item = configuredItems.get(layout.getId());
                Cell cell = new Cell(item, layout);
                LinearLayout group = itemGroup(item, layout, cell);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                if (row.getChildCount() > 0) params.leftMargin = itemSpacing(style);
                row.addView(group, params);
                cells.put(item.getId(), cell);
            }
        }
        tint(color);
    }

    private boolean applyLayout(Monitor.DisplayProfile next) {
        if (profile.getItemsPerRow() != next.getItemsPerRow() || profile.getLegacySpacing() != next.getLegacySpacing()
                || profile.getItemsCount() != next.getItemsCount()) return false;
        for (int i = 0; i < next.getItemsCount(); i++) {
            Monitor.ItemLayout a = profile.getItems(i);
            Monitor.ItemLayout b = next.getItems(i);
            if (!a.getId().equals(b.getId()) || a.getEnabled() != b.getEnabled() || a.getOrder() != b.getOrder()
                    || a.getShowBar() != b.getShowBar() || a.getShowUsage() != b.getShowUsage()
                    || a.getShowFrequency() != b.getShowFrequency() || a.getShowFrequencyUnit() != b.getShowFrequencyUnit()) return false;
        }
        for (int i = 0; i < getChildCount(); i++) {
            if (DisplayProfiles.rowLimit(profile, i) != DisplayProfiles.rowLimit(next, i)) return false;
        }
        boolean safeAreaChanged = profile.getSafeLeftDp() != next.getSafeLeftDp()
                || profile.getSafeRightDp() != next.getSafeRightDp();
        profile = next;
        if (safeAreaChanged) requestLayout();
        for (int i = 0; i < getChildCount(); i++) {
            StripRow row = (StripRow) getChildAt(i);
            Monitor.Row style = DisplayProfiles.rowStyle(next, i);
            positionRow(row, style);
            if (i > 0) setMargin(row, dp(next.getRowSpacingDp()), 0, 0);
            for (int j = 1; j < row.getChildCount(); j++) setMargin(row.getChildAt(j), 0, itemSpacing(style), 0);
        }
        for (Monitor.ItemLayout layout : next.getItemsList()) {
            Cell cell = cells.get(layout.getId());
            if (cell != null) positionCell(cell, layout);
        }
        return true;
    }

    private void positionRow(StripRow row, Monitor.Row style) {
        // Preserve the old visual anchor without reserving empty pixels at the end.
        int offset = dp(profile.getOffsetXDp()) + dp(style.getOffsetXDp()) - (profile.getLegacySpacing() ? dp(4) : 0);
        if (row.offsetX != offset) {
            row.offsetX = offset;
            row.requestLayout();
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int available = Math.max(0, MeasureSpec.getSize(widthSpec) - 1);
        int left = profile == null ? 0 : dp(profile.getSafeLeftDp());
        int right = profile == null ? 0 : dp(profile.getSafeRightDp());
        if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && left + right > available) {
            left = Math.round((float) available * left / (left + right));
            right = available - left;
        }
        if (left != getPaddingLeft() || right != getPaddingRight()) setPadding(left, 0, right, 0);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        for (int i = 0; i < getChildCount(); i++) {
            StripRow row = (StripRow) getChildAt(i);
            int offset = row.offsetX;
            if (getPaddingLeft() > 0) offset = Math.max(offset, getPaddingLeft() - row.getLeft());
            if (getPaddingRight() > 0) offset = Math.min(offset, getWidth() - getPaddingRight() - row.getRight());
            row.setTranslationX(offset);
        }
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (getPaddingLeft() == 0 && getPaddingRight() == 0) {
            super.dispatchDraw(canvas);
            return;
        }
        int saved = canvas.save();
        if (canvas.getClipBounds(clipBounds)) {
            if (getPaddingLeft() > 0) clipBounds.left = Math.max(clipBounds.left, getPaddingLeft());
            if (getPaddingRight() > 0) clipBounds.right = Math.min(clipBounds.right, getWidth() - getPaddingRight());
            canvas.clipRect(clipBounds);
        }
        super.dispatchDraw(canvas);
        canvas.restoreToCount(saved);
    }

    private int itemSpacing(Monitor.Row row) {
        float spacing = row.getItemSpacingDp();
        // Match the old negative margin rounding for the inherited spacing values.
        return profile.getLegacySpacing() ? dp(8) + (int) (spacing * getResources().getDisplayMetrics().density + .5f) : dp(spacing);
    }

    private static void setMargin(View view, int top, int left, int right) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        if (params.topMargin == top && params.leftMargin == left && params.rightMargin == right) return;
        params.setMargins(left, top, right, params.bottomMargin);
        view.setLayoutParams(params);
    }

    private LinearLayout itemGroup(Monitor.Item item, Monitor.ItemLayout layout, Cell cell) {
        LinearLayout group = new LinearLayout(getContext());
        cell.group = group;
        group.setGravity(Gravity.CENTER_VERTICAL);
        group.setClipChildren(false);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        if (profile.getLegacySpacing() && DisplayProfiles.hasLabel(item)) labelParams.rightMargin = dp(1);
        group.addView(cell.label, labelParams);
        if (cell.bar != null) {
            boolean cpu = item.getId().equals("cpu");
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                    dp(profile.getLegacySpacing() ? (cpu ? 24 : 5) : (cpu ? 23 : 4)),
                    dp(Math.max(5, item.getValueSp() * (profile.getLegacySpacing() ? 6f / 7f : .8f))));
            group.addView(cell.bar, barParams);
        }
        if (cell.usage != null) group.addView(cell.usage);
        if (cell.frequency != null) {
            group.addView(cell.frequency, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
        if (cell.value != null) group.addView(cell.value);
        positionCell(cell, layout);
        return group;
    }

    private void positionCell(Cell cell, Monitor.ItemLayout layout) {
        cell.layout = layout;
        cell.group.setTranslationX(dp(DisplayProfiles.offsetX(layout)));
        cell.group.setTranslationY(dp(DisplayProfiles.offsetY(layout)));
        if (cell.bar != null) {
            float gap = cell.usage != null ? layout.getBarUsageGapDp()
                    : cell.frequency != null ? layout.getBarUsageGapDp() + layout.getUsageFrequencyGapDp() : 0f;
            setMargin(cell.bar, 0, dp(2), dp(gap));
        }
        if (cell.frequency != null && cell.usage != null) setMargin(cell.frequency, 0, dp(layout.getUsageFrequencyGapDp()), 0);
    }

    void tint(int color) {
        this.color = color;
        for (Cell cell : cells.values()) {
            cell.label.setTextColor(color);
            if (cell.value != null) cell.value.setTextColor(color);
            if (cell.usage != null) cell.usage.setTextColor(color);
            cell.tintFrequency(color);
            if (cell.bar != null) { cell.bar.tint = color; cell.bar.invalidate(); }
        }
    }

    void update(Map<String, Monitor.Sample> samples, boolean connected) {
        if (config == null) return;
        updateClock();
        long now = SystemClock.elapsedRealtime();
        for (Cell cell : cells.values()) {
            Monitor.Item item = cell.item;
            String id = item.getId();
            if (id.equals("time") || id.equals("date")) continue;
            Monitor.Sample sample = samples.get(id);
            boolean valid = sample != null && sample.getQuality() == Monitor.Quality.VALID;
            boolean old = !connected || sample != null && (sample.getQuality() == Monitor.Quality.STALE
                    || sample.getBoottimeMs() > now
                    || now - sample.getBoottimeMs() > (id.equals("fps") ? 3000L : Math.max(5000L, item.getIntervalMs() * 3L)));
            if (!valid && (sample == null || sample.getQuality() != Monitor.Quality.STALE)) {
                String placeholder = sample != null && sample.getQuality() == Monitor.Quality.WARMING_UP ? "…" : "--";
                showParts(cell, placeholder, placeholder, placeholder, .55f);
                if (cell.bar != null) cell.bar.update(null);
                continue;
            }
            float alpha = old ? .55f : 1f;
            String prefix = old && !profile.getLegacySpacing() ? "~" : "";
            if (cell.usage != null) {
                String usage = sample.getHasUsage() ? number(sample.getValue(), item.getDecimals()) + item.getUnit() : "--";
                showPart(cell.usage, prefix + usage, alpha);
            }
            if (cell.frequency != null) cell.showFrequency(sample, prefix, alpha);
            if (cell.value != null) showPart(cell.value, prefix + format(item, sample), alpha);
            cell.label.setAlpha(alpha);
            if (cell.bar != null) {
                cell.bar.setAlpha(alpha);
                List<Double> values = sample.getValuesList();
                if (id.equals("gpu") && values.isEmpty()) values = java.util.Collections.singletonList(sample.getValue());
                cell.bar.update(sample.getHasUsage() ? values : null);
            }
        }
    }

    void updateClock() {
        Cell time = cells.get("time");
        Cell date = cells.get("date");
        if (time != null) showValue(time, clock("time"), 1f);
        if (date != null) showValue(date, clock("date"), 1f);
    }

    private void showParts(Cell cell, String value, String usage, String frequency, float alpha) {
        if (cell.value != null) showPart(cell.value, value, alpha);
        if (cell.usage != null) showPart(cell.usage, usage, alpha);
        if (cell.frequency != null) cell.showFrequency(null, frequency, alpha);
        cell.label.setAlpha(alpha);
    }

    private void showValue(Cell cell, String value, float alpha) {
        if (cell.value != null) showPart(cell.value, value, alpha);
        cell.label.setAlpha(alpha);
    }

    private void showPart(TextView view, String value, float alpha) {
        if (!value.contentEquals(view.getText())) {
            float width = view.getPaint().measureText(value) / view.getTextScaleX();
            view.setTextScaleX(width > view.getMaxWidth() ? view.getMaxWidth() / width : 1f);
            view.setText(value);
        }
        view.setAlpha(alpha);
    }

    private String clock(String id) {
        if (id.equals("time")) return new SimpleDateFormat((config.getClock24H() ? "HH:mm" : "hh:mm")
                + (config.getClockSeconds() ? ":ss" : "") + (config.getClock24H() ? "" : " a"), Locale.getDefault()).format(new Date());
        StringBuilder pattern = new StringBuilder();
        if (config.getDateYear()) pattern.append("yyyy");
        if (config.getDateMonth()) { if (pattern.length() > 0) pattern.append('/'); pattern.append("MM"); }
        if (config.getDateDay()) { if (pattern.length() > 0) pattern.append('/'); pattern.append("dd"); }
        return pattern.length() == 0 ? "" : new SimpleDateFormat(pattern.toString(), Locale.getDefault()).format(new Date());
    }

    private String frequency(Monitor.Item item, Monitor.ItemLayout layout, Monitor.Sample sample) {
        String value;
        if (item.getId().equals("cpu") && sample.getMinimum() != sample.getMaximum()) {
            value = number(sample.getMinimum(), item.getDecimals()) + "-" + number(sample.getMaximum(), item.getDecimals());
        } else value = number(sample.getMaximum(), item.getDecimals());
        if (layout.getShowFrequencyUnit()) value += "MHz";
        return value;
    }

    private static String format(Monitor.Item item, Monitor.Sample sample) {
        double value = sample.getValue();
        if (!Double.isFinite(value)) return "--";
        switch (item.getId()) {
            case "cpu": case "gpu": return "";
            case "ram": case "swap": return number(value, item.getDecimals()) + "%";
            case "battery_temperature": case "cpu_temperature": return number(value, item.getDecimals()) + item.getUnit();
            case "battery_power": return signed(value, item.getDecimals()) + "W";
            case "battery_voltage": return item.getUnit().equals("mV") ? number(value * 1000, item.getDecimals()) + "mV" : number(value, item.getDecimals()) + "V";
            case "battery_current": return item.getUnit().equals("mA") ? signed(value * 1000, item.getDecimals()) + "mA" : signed(value, item.getDecimals()) + "A";
            case "fps": return number(value, item.getDecimals()) + (sample.getSource().toLowerCase(Locale.ROOT).contains("panel") ? "屏" : "");
            case "network": return "↓" + rate(value, item) + " ↑" + (sample.getValuesCount() > 0 ? rate(sample.getValues(0), item) : "--");
            default: return number(value, item.getDecimals()) + sample.getUnit();
        }
    }

    private static String rate(double bytes, Monitor.Item item) {
        switch (item.getUnit()) {
            case "B/s": return number(bytes, item.getDecimals()) + " B/s";
            case "KB/s": return number(bytes / 1024, item.getDecimals()) + " KB/s";
            case "MB/s": return number(bytes / (1024 * 1024), item.getDecimals()) + " MB/s";
            default:
                if (Math.abs(bytes) >= 1024 * 1024) return number(bytes / (1024 * 1024), item.getDecimals()) + " MB/s";
                if (Math.abs(bytes) >= 1024) return number(bytes / 1024, item.getDecimals()) + " KB/s";
                return number(bytes, item.getDecimals()) + " B/s";
        }
    }
    private static String signed(double value, int decimals) { return value > 0 ? "+" + number(value, decimals) : number(value, decimals); }
    static String number(double value, int mode) {
        int places = mode <= 2 ? Math.max(0, mode) : mode == 3 ? (Math.abs(value) < 10 ? 2 : 1)
                : mode == 4 ? (Math.abs(value) < 10 ? 2 : 0)
                : mode == 6 ? (value < 100 ? 1 : 0) : (Math.abs(value) < 10 ? 1 : 0);
        return String.format(Locale.US, "%." + places + "f", value);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String numberProbe(int max, int decimals) {
        String probe = number(max, decimals);
        if (decimals >= 3 && decimals <= 5) {
            String shortProbe = number(9.99, decimals);
            if (shortProbe.length() > probe.length()) return shortProbe;
        }
        return probe;
    }
    private final class Cell {
        final Monitor.Item item;
        Monitor.ItemLayout layout;
        LinearLayout group;
        final TextView label;
        final TextView value;
        final TextView usage;
        final View frequency;
        final TextView frequencyValue;
        final TextView frequencyMax;
        final List<TextView> frequencySymbols = new ArrayList<>(3);
        final Bars bar;
        Cell(Monitor.Item item, Monitor.ItemLayout layout) {
            this.item = item;
            this.layout = layout;
            label = text(item.getLabelSp());
            if (DisplayProfiles.hasLabel(item)) label.setText(item.getLabel() + ":");
            else label.setVisibility(GONE);
            boolean cpuGpu = item.getId().equals("cpu") || item.getId().equals("gpu");
            value = cpuGpu ? null : fixedText(item.getValueSp(), valueProbe(item));
            String usageProbe = numberProbe(profile.getLegacySpacing() ? 99 : 100, item.getDecimals()) + "%";
            usage = cpuGpu && layout.getShowUsage() ? fixedText(item.getValueSp(), usageProbe) : null;
            if (usage != null && profile.getLegacySpacing()) usage.setGravity(Gravity.CENTER);
            boolean cpu = item.getId().equals("cpu");
            String frequencyNumber = numberProbe(profile.getLegacySpacing() && !cpu ? 999 : 9999, item.getDecimals());
            String frequencyProbe = cpu ? frequencyNumber + "-" + frequencyNumber : frequencyNumber;
            if (layout.getShowFrequencyUnit()) frequencyProbe += "MHz";
            if (!cpuGpu || !layout.getShowFrequency()) {
                frequency = null;
                frequencyValue = null;
                frequencyMax = null;
            } else if (!profile.getLegacySpacing()) {
                frequencyValue = fixedText(item.getValueSp(), frequencyProbe);
                frequencyMax = null;
                frequency = frequencyValue;
            } else {
                LinearLayout parts = new LinearLayout(getContext());
                parts.setGravity(Gravity.CENTER_VERTICAL);
                addFrequencySymbol(parts, "(");
                frequencyValue = fixedText(item.getValueSp(), frequencyNumber);
                frequencyValue.setGravity(Gravity.CENTER);
                parts.addView(frequencyValue);
                if (cpu) {
                    addFrequencySymbol(parts, "-");
                    frequencyMax = fixedText(item.getValueSp(), frequencyNumber);
                    frequencyMax.setGravity(Gravity.CENTER);
                    parts.addView(frequencyMax);
                } else frequencyMax = null;
                addFrequencySymbol(parts, layout.getShowFrequencyUnit() ? "MHz)" : ")");
                frequency = parts;
            }
            bar = cpuGpu && layout.getShowBar() ? new Bars(getContext(), cpu ? config.getCpuBarColored() : config.getGpuBarColored()) : null;
        }
        private void addFrequencySymbol(LinearLayout parts, String symbol) {
            TextView text = text(item.getValueSp());
            text.setText(symbol);
            parts.addView(text);
            frequencySymbols.add(text);
        }
        void tintFrequency(int color) {
            if (frequencyValue == null) return;
            frequencyValue.setTextColor(color);
            if (frequencyMax != null) frequencyMax.setTextColor(color);
            for (TextView symbol : frequencySymbols) symbol.setTextColor(color);
        }
        void showFrequency(Monitor.Sample sample, String prefix, float alpha) {
            boolean valid = sample != null && sample.getHasFrequency();
            if (frequencySymbols.isEmpty()) {
                showPart(frequencyValue, sample == null ? prefix : prefix + (valid ? frequency(item, layout, sample) : "--"), alpha);
                return;
            }
            double first = !valid ? 0 : frequencyMax == null ? sample.getMaximum() : sample.getMinimum();
            showPart(frequencyValue, valid ? number(first, item.getDecimals()) : sample == null ? prefix : "--", alpha);
            if (frequencyMax != null) showPart(frequencyMax, valid ? number(sample.getMaximum(), item.getDecimals()) : "", alpha);
            for (TextView symbol : frequencySymbols) {
                symbol.setVisibility(valid ? VISIBLE : INVISIBLE);
                symbol.setAlpha(alpha);
            }
        }
        private TextView text(float sp) {
            TextView view = new TextView(getContext());
            view.setTextSize(Math.max(5, Math.min(32, sp)));
            view.setTypeface(Typeface.MONOSPACE, config.getBold() ? Typeface.BOLD : Typeface.NORMAL);
            view.setSingleLine(true);
            view.setIncludeFontPadding(true);
            view.setTextColor(color);
            return view;
        }
        private TextView fixedText(float sp, String probe) {
            TextView view = text(sp);
            view.setWidth((int) Math.ceil(view.getPaint().measureText(profile.getLegacySpacing() ? probe : "~" + probe)));
            return view;
        }
        private String valueProbe(Monitor.Item item) {
            String value = numberProbe(9999, item.getDecimals());
            if (profile.getLegacySpacing()) {
                switch (item.getId()) {
                    case "ram": case "swap": value = number(999, item.getDecimals()); break;
                    case "battery_temperature": case "cpu_temperature": value = number(99.9, item.getDecimals()); break;
                    case "battery_power": value = number(99.9, item.getDecimals()); break;
                    case "battery_voltage": value = number(item.getUnit().equals("mV") ? 9999 : 9.99, item.getDecimals()); break;
                    case "battery_current": value = number(item.getUnit().equals("mA") ? 9999 : 9.99, item.getDecimals()); break;
                    case "fps": value = item.getDecimals() == 6 ? "99.9" : number(999, item.getDecimals()); break;
                }
            }
            switch (item.getId()) {
                case "time": return (config.getClockSeconds() ? "00:00:00" : "00:00") + (config.getClock24H() ? "" : " PM");
                case "date": return "0000/00/00";
                case "battery_power": return profile.getLegacySpacing() && item.getDecimals() == 3 ? "+99.99W" : "-" + value + "W";
                case "battery_voltage": return value + item.getUnit();
                case "battery_current": return "-" + value + item.getUnit();
                case "fps": return profile.getLegacySpacing() ? value : value + "屏";
                case "network": return "↓" + value + " MB/s ↑" + value + " MB/s";
                default: return value + item.getUnit();
            }
        }
    }

    private static final class StripRow extends LinearLayout {
        int offsetX;

        StripRow(Context context) { super(context); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightSpec);
            int naturalWidth = getMeasuredWidth();
            int visibleWidth = resolveSize(naturalWidth, widthSpec);
            // Give each cell its full width so Android cannot clip the last value.
            setPivotX(0);
            setScaleX(naturalWidth > visibleWidth && visibleWidth > 0 ? (float) visibleWidth / naturalWidth : 1f);
            setMeasuredDimension(visibleWidth, getMeasuredHeight());
        }
    }

    private static final class Bars extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private List<Double> values = new ArrayList<>();
        int tint = 0xffffffff;
        private final boolean colored;
        Bars(Context context, boolean colored) { super(context); this.colored = colored; }
        void update(List<Double> next) { values = next == null ? new ArrayList<>() : new ArrayList<>(next); invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (values.isEmpty()) return;
            float gap = getResources().getDisplayMetrics().density * .5f;
            float width = Math.max(1, (getWidth() - gap * (values.size() - 1)) / values.size());
            for (int i = 0; i < values.size(); i++) {
                float x = i * (width + gap);
                paint.setColor((tint & 0xffffff) | 0x40000000);
                canvas.drawRect(x, 0, x + width, getHeight(), paint);
                float usage = (float) Math.max(0, Math.min(100, values.get(i)));
                int fill = tint;
                if (colored) {
                    fill = usage >= 85f ? 0xffea4335 : 0xff4285f4;
                }
                paint.setColor(fill);
                canvas.drawRect(x, getHeight() * (1 - usage / 100), x + width, getHeight(), paint);
            }
        }
    }
}
