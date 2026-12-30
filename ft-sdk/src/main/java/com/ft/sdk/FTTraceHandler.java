package com.ft.sdk;

import com.ft.sdk.garble.utils.Constants;
import com.ft.sdk.garble.utils.LogUtils;
import com.ft.sdk.garble.utils.SkyWalkingUtils;
import com.ft.sdk.garble.utils.Utils;

import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;

/**
 * author: huangDianHua
 * time: 2020/9/16 11:34:48
 * description: trace data processing
 */
public class FTTraceHandler extends FTTraceInterceptor.TraceRUMLinkable {
    private static final String TAG = Constants.LOG_TAG_PREFIX + "FTTraceHandler";
    /** Trace ID header for Zipkin B3 multi-header propagation. */
    public static final String ZIPKIN_TRACE_ID = "X-B3-TraceId";
    /** Span ID header for Zipkin B3 multi-header propagation. */
    public static final String ZIPKIN_SPAN_ID = "X-B3-SpanId";
    /** Sampling decision header for Zipkin B3 multi-header propagation. */
    public static final String ZIPKIN_SAMPLED = "X-B3-Sampled";
    /** Zipkin B3 header carrying the trace ID, span ID and sampling decision together. */
    public static final String ZIPKIN_B3_HEADER = "b3";
    /** W3C Trace Context header carrying the version, trace ID, parent ID and trace flags. */
    public static final String W3C_TRACEPARENT_KEY = "traceparent";
    /** Jaeger header carrying the trace ID, span ID, parent span ID and flags. */
    public static final String JAEGER_KEY = "uber-trace-id";
    /** Header for SkyWalking v3 cross-process trace propagation. */
    public static final String SKYWALKING_V3_SW_8 = "sw8";
//    public static final String SKYWALKING_V3_SW_6 = "sw6";

    /** Datadog header carrying the trace ID. */
    public static final String DD_TRACE_TRACE_ID_KEY = "x-datadog-trace-id";

    /** Datadog header identifying the parent span of the downstream request. */
    public static final String DD_TRACE_PARENT_SPAN_ID_KEY = "x-datadog-parent-id";
    /** Datadog header carrying the sampling priority for the trace. */
    public static final String DD_TRACE_SAMPLING_PRIORITY_KEY = "x-datadog-sampling-priority";
    /** Datadog header identifying {@code rum} as the origin of the trace. */
    public static final String DD_TRACE_ORIGIN_KEY = "x-datadog-origin";
    /**
     * Whether sampling is possible
     */
    private final boolean enableTrace;
    /**
     * Request start time
     */
    private final long requestTime = Utils.getCurrentNanoTime();
    private String traceID = "";
    private String spanID = "";

    private final FTTraceConfig config;

    @Override
    public String getTraceID() {
        return traceID;
    }

    @Override
    public String getSpanID() {
        return spanID;
    }

    FTTraceHandler() {
        config = FTTraceConfigManager.get().getConfig();
        enableTrace = config != null && Utils.enableTraceSamplingRate(config.getSamplingRate());

    }

    HashMap<String, String> getTraceHeader(String httpUrl) {
        URL url = null;
        try {
            url = Utils.parseFromUrl(httpUrl);
        } catch (URISyntaxException e) {
            LogUtils.e(TAG, LogUtils.getStackTraceString(e));
            return new HashMap<>();
        } catch (MalformedURLException e) {
            LogUtils.e(TAG, LogUtils.getStackTraceString(e));
            return new HashMap<>();
        }
        return getTraceHeader(url);
    }

    HashMap<String, String> getTraceHeader(URL httpUrl) {

        if (config == null) return new HashMap<>();
        HashMap<String, String> headers = new HashMap<>();
        String sampled;
        //Capture data content
        if (enableTrace) {
            sampled = "1";
        } else {
            sampled = "0";
        }

        //Add markers to the data
        if (config.getTraceType() == TraceType.ZIPKIN_MULTI_HEADER
                || config.getTraceType() == TraceType.ZIPKIN_SINGLE_HEADER
                || config.getTraceType() == TraceType.JAEGER || config.getTraceType() == TraceType.TRACEPARENT) {
            traceID = Utils.randomUUID().toLowerCase(Locale.ROOT);
            spanID = Utils.getGUID_16();
        } else if (config.getTraceType() == TraceType.DDTRACE) {
            traceID = String.valueOf(Utils.getDDtraceNewId());
            spanID = String.valueOf(Utils.getDDtraceNewId());
        }

        if (config.getTraceType() == TraceType.ZIPKIN_MULTI_HEADER) {
            headers.put(ZIPKIN_SPAN_ID, spanID);
            headers.put(ZIPKIN_TRACE_ID, traceID);
            headers.put(ZIPKIN_SAMPLED, sampled);
        } else if (config.getTraceType() == TraceType.ZIPKIN_SINGLE_HEADER) {
            headers.put(ZIPKIN_B3_HEADER, traceID + "-" + spanID + "-" + sampled);
        } else if (config.getTraceType() == TraceType.TRACEPARENT) {
            String version = "00";
            String sampledStr = "0" + sampled;
            String parentID = spanID;
            headers.put(W3C_TRACEPARENT_KEY, version + "-" + traceID + "-" + parentID + "-" + sampledStr);
        } else if (config.getTraceType() == TraceType.JAEGER) {
            String parentSpanID = "0";
            headers.put(JAEGER_KEY, traceID + ":" + spanID + ":" + parentSpanID + ":" + sampled);
        } else if (config.getTraceType() == TraceType.DDTRACE) {
            traceID = String.valueOf(Utils.getDDtraceNewId());
            spanID = String.valueOf(Utils.getDDtraceNewId());
            headers.put(DD_TRACE_ORIGIN_KEY, "rum");
            headers.put(DD_TRACE_SAMPLING_PRIORITY_KEY, enableTrace ? "2" : "-1");
            headers.put(DD_TRACE_PARENT_SPAN_ID_KEY, spanID);
            headers.put(DD_TRACE_TRACE_ID_KEY, traceID);
        } else if (config.getTraceType() == TraceType.SKYWALKING) {
            SkyWalkingUtils skyWalkingUtils = new SkyWalkingUtils(SkyWalkingUtils.SkyWalkingVersion.V3, sampled, requestTime, httpUrl, config.serviceName);
            traceID = skyWalkingUtils.getNewTraceId();
            spanID = skyWalkingUtils.getNewParentTraceId() + "0";
            headers.put(SKYWALKING_V3_SW_8, skyWalkingUtils.getSw());
        }
//        else if (FTHttpConfig.get().traceType == TraceType.SKYWALKING_V2) {
//            SkyWalkingUtils skyWalkingUtils = new SkyWalkingUtils(SkyWalkingUtils.SkyWalkingVersion.V2, sampled, requestTime, httpUrl);
//            traceID = skyWalkingUtils.getNewTraceId();
//            spanID = skyWalkingUtils.getNewParentTraceId() + "0";
//            headers.put(SKYWALKING_V3_SW_6, skyWalkingUtils.getSw());
//        }
        return headers;
    }

//    void traceDataUpload(JSONObject content, String operationName, boolean isError) {
//        if (!enableTrace) {
//            return;
//        }
//        //Request end time
//        long responseTime = Utils.getCurrentNanoTime();
//        long duration = (responseTime - requestTime) / 1000;
//
//        String endPoint = httpUrl.getHost() + ":" + httpUrl.getPort();
//
//        TraceBean traceBean = new TraceBean(config.getTraceType().toString(), content, requestTime);
//        traceBean.setOperationName(operationName);
//        traceBean.setDuration(duration);
//        traceBean.setSpanType("entry");
//        traceBean.setEndpoint(endPoint);
//        traceBean.setStatus(isError ? "error" : "ok");
//        traceBean.setServiceName(config.getServiceName());
//        traceBean.setSpanID(spanID);
//        traceBean.setTraceID(traceID);
//        FTTrackInner.getInstance().traceBackground(traceBean);
//    }


}
