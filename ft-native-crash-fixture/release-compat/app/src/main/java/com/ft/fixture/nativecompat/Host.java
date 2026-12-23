package com.ft.fixture.nativecompat;

import android.content.Context;
import android.content.Intent;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import com.ft.sdk.nativelib.NativeEngineInit;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class Host {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static boolean initialized;
    static native boolean runFault();
    static void start(Context context, String role, Intent intent) {
        Context app = context.getApplicationContext();
        String op = intent.getStringExtra("op");
        String run = intent.getStringExtra("run");
        if (run == null || !run.matches("[A-Za-z0-9_-]{1,60}")) return;
        WORK.execute(() -> {
            File dir = new File(new File(app.getFilesDir(), "gates"), run);
            try {
                if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("gate directory");
                perform(app, dir, role, op);
            } catch (Throwable e) {
                Log.e("NativeCompat", role + " " + op, e);
                try { write(dir, role + ".error", e.toString()); } catch (IOException ignored) {}
            }
        });
    }
    private static void perform(Context app, File dir, String role, String op) throws Exception {
        boolean race = "race".equals(op);
        boolean seed = "seed".equals(op);
        boolean crash = "crash".equals(op);
        if (!race && !seed && !crash) return;
        int pid = Process.myPid();
        if (!new File(dir, role + "." + op + ".once").createNewFile()) return;
        long target = 0L;
        if (race) {
            write(dir,role+".ready","pid="+pid);
            File release = new File(dir,"release");
            if ("main".equals(role)) {
                waitFor(new File(dir,"remote.ready"));
                write(dir, "release", Long.toString(SystemClock.elapsedRealtimeNanos()+400000000L));
            }
            waitFor(release);
            try (BufferedReader reader=new BufferedReader(new FileReader(release))) {
                target=Long.parseLong(reader.readLine());
            }
            while (SystemClock.elapsedRealtimeNanos() < target-1000000L) SystemClock.sleep(1L);
            while (SystemClock.elapsedRealtimeNanos() < target) Thread.yield();
        }
        long start = SystemClock.elapsedRealtimeNanos();
        boolean fresh = !initialized;
        ProbeApplication.Rendezvous probe = race ? ProbeApplication.arm(dir, role) : null;
        try {
            if (fresh) {
                NativeEngineInit.init(app, new File(app.getFilesDir(),"reports").getPath(), true, false);
                initialized=true;
            }
        } finally {
            if (race) ProbeApplication.disarm();
        }
        if (race && (!fresh || probe.inside == 0 || probe.passed == 0))
            throw new IllegalStateException("Fresh init did not reach the actual resolver barrier");
        long end = SystemClock.elapsedRealtimeNanos();
        if (seed) {
            File sentinel = new File(app.getFilesDir(),"upgrade-marker");
            if (!sentinel.exists()) write(app.getFilesDir(),"upgrade-marker","pid="+pid+" build="+BuildConfig.VERSION_CODE+" stamp="+start);
        }
        String state = "pid="+pid+" startNs="+start+" endNs="+end+" targetNs="+target+
            " fresh="+fresh+" versionCode="+BuildConfig.VERSION_CODE;
        if (race) state += " insideNs="+probe.inside+" passedNs="+probe.passed+" point="+probe.point;
        write(dir,role+".end",state);
        if (crash) {
            System.loadLibrary("fixture_a");
            write(dir,role+".triggered",state);
            runFault();
            throw new IllegalStateException("Expected synchronous page fault");
        }
    }
    static void waitFor(File f) throws IOException {
        long end = SystemClock.elapsedRealtime()+15000;
        while (!f.isFile() && SystemClock.elapsedRealtime()<end) SystemClock.sleep(10);
        if (!f.isFile()) throw new IOException("timeout "+f);
    }
    static void write(File dir,String name,String data) throws IOException {
        File tmp = File.createTempFile("compat-", ".tmp",dir);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write((data+"\n").getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(new File(dir,name))) throw new IOException("rename " + name);
    }
}
