package com.ft.fixture.nativecompat;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;

/** Race-only barrier at the resolver's actual context lookup. */
public class ProbeApplication extends Application {
    private static final ThreadLocal<Rendezvous> ACTIVE = new ThreadLocal<>();

    static class Rendezvous {
        final File dir;
        final String role;
        final String point;
        long inside;
        long passed;
        Rendezvous(File dir, String role) {
            this.dir = dir;
            this.role = role;
            this.point = Build.VERSION.SDK_INT < 29 ? "getNoBackupFilesDir" : "getApplicationInfo";
        }
    }
    static Rendezvous arm(File dir, String role) {
        Rendezvous probe = new Rendezvous(dir, role);
        ACTIVE.set(probe);
        return probe;
    }
    static void disarm() { ACTIVE.remove(); }
    private static void rendezvous(String point) {
        Rendezvous probe = ACTIVE.get();
        if (probe == null || probe.inside != 0 || !probe.point.equals(point)) return;
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        boolean resolver = false;
        StringBuilder engineStack = new StringBuilder();
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("ftnative.") || name.startsWith("com.ft.sdk.nativelib.")) {
                engineStack.append(frame.toString()).append('|');
            }
            // In the prebuilt JAR in this fixture ftnative.j is NativeDumper. The earlier
            // NativeCrash.init -> getApplicationInfo call must not release the barrier.
            if (name.equals("ftnative.j") || name.equals("ftnative.NativeDumper")) resolver = true;
        }
        if (!resolver) return;
        probe.inside = SystemClock.elapsedRealtimeNanos();
        try {
            Host.write(probe.dir, probe.role+".inside", "pid="+Process.myPid()+" ns="+probe.inside+
                " point="+point+" stack="+engineStack.toString());
            String peer = "main".equals(probe.role) ? "remote" : "main";
            Host.waitFor(new File(probe.dir, peer+".inside"));
            probe.passed = SystemClock.elapsedRealtimeNanos();
        } catch (IOException e) {
            throw new IllegalStateException("Missing peer in the actual dumper resolver", e);
        }
    }
    @Override public File getNoBackupFilesDir() {
        rendezvous("getNoBackupFilesDir");
        return super.getNoBackupFilesDir();
    }
    @Override public ApplicationInfo getApplicationInfo() {
        rendezvous("getApplicationInfo");
        return super.getApplicationInfo();
    }
}
