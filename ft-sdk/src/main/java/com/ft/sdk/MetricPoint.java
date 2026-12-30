package com.ft.sdk;

import com.ft.sdk.garble.bean.DataType;
import com.ft.sdk.garble.bean.SyncData;
import com.ft.sdk.garble.threadpool.RunnerCompleteCallBack;
import com.ft.sdk.garble.utils.Utils;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Caller-owned maps are never retained. Only the writer touches a point after enqueue. */
final class MetricPoint {
    final String measurement;
    final HashMap<String, Object> tags = new LinkedHashMap<>();
    private final HashMap<String, Object> fields = new LinkedHashMap<>();
    private final Map<String, String> links = new LinkedHashMap<>();
    long time;
    String issueKey; // Internal only. Never a time-series tag.
    RunnerCompleteCallBack issueCompletion;

    MetricPoint(String measurement, Map<String, String> tags, Map<String, ? extends Number> fields) {
        requireText(measurement);
        if (measurement.startsWith("#") || fields == null || fields.isEmpty()) {
            throw new IllegalArgumentException();
        }
        this.measurement = measurement;
        if (tags != null) {
            for (Map.Entry<String, String> entry : tags.entrySet()) {
                requireText(entry.getKey());
                requireText(entry.getValue());
                this.tags.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, ? extends Number> entry : fields.entrySet()) {
            requireText(entry.getKey());
            if (this.tags.containsKey(entry.getKey())) throw new IllegalArgumentException();
            checkNumber(entry.getValue());
            this.fields.put(entry.getKey(), entry.getValue());
        }
    }

    void link(List<String> selected, String key, String value) {
        if (selected.contains(key)) link(key, value);
    }

    // Values read from the SDK's pre-modified global context must not be masked twice.
    void link(String key, String value) {
        if (value == null) return;
        if (fields.containsKey(key)) throw new IllegalArgumentException();
        tags.remove(key);
        links.put(key, value);
    }

    SyncData toRecord(SyncDataHelper helper) {
        helper.applyModifier(tags);
        helper.applyModifier(fields);
        // The SDK already applied the data modifier to its own context at initialization.
        tags.putAll(links);
        String uuid = Utils.getGUID_16();
        if (helper.appLineModifier(DataType.METRIC, measurement, uuid, tags, fields)) return null;
        SyncData data = new SyncData(DataType.METRIC);
        data.setTime(time);
        data.setUuid(uuid); // Internal cache identity only, never a time-series dimension.
        data.setDataString(line());
        return data;
    }

    // Keep full floating-point precision and integer types regardless of RUM compatibility settings.
    String line() {
        StringBuilder result = new StringBuilder(escape(measurement, false));
        for (Map.Entry<String, Object> tag : tags.entrySet()) {
            if (!(tag.getValue() instanceof String)) throw new IllegalArgumentException();
            result.append(',').append(escape(tag.getKey(), true)).append('=')
                    .append(escape((String) tag.getValue(), true));
        }
        char delimiter = ' ';
        for (Map.Entry<String, Object> field : fields.entrySet()) {
            Object value = field.getValue();
            checkNumber(value);
            result.append(delimiter).append(escape(field.getKey(), true)).append('=').append(value);
            if (!(value instanceof Float || value instanceof Double)) result.append('i');
            delimiter = ',';
        }
        return result.append(' ').append(time).append('\n').toString();
    }

    private static void checkNumber(Object value) {
        if (value instanceof Long || value instanceof Integer || value instanceof Short
                || value instanceof Byte) return;
        if (value instanceof Float || value instanceof Double) {
            double number = ((Number) value).doubleValue();
            if (!Double.isNaN(number) && !Double.isInfinite(number)) return;
        }
        throw new IllegalArgumentException();
    }

    private static void requireText(String value) {
        if (value == null || value.trim().isEmpty() || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException();
        }
    }

    private static String escape(String value, boolean escapeEquals) {
        requireText(value);
        String escaped = value.replace("\\", "\\\\").replace(",", "\\,").replace(" ", "\\ ");
        return escapeEquals ? escaped.replace("=", "\\=") : escaped;
    }
}
