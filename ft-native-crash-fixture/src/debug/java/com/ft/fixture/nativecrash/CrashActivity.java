package com.ft.fixture.nativecrash;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Bundle;
import android.util.Log;

import com.ft.sdk.nativelib.NativeEngineInit;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import dalvik.system.BaseDexClassLoader;

public class CrashActivity extends Activity {
    private static native void triggerNativeCrash();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ApplicationInfo app = getApplicationInfo();
        boolean extractsLibraries = (app.flags & ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) != 0;
        if (extractsLibraries != BuildConfig.LEGACY_PACKAGING) {
            throw new IllegalStateException("Installed JNI packaging differs from the fixture build");
        }
        BaseDexClassLoader loader = (BaseDexClassLoader) NativeEngineInit.class.getClassLoader();
        String path = loader.findLibrary("ft_native_dump_mgr");
        if (path == null) throw new IllegalStateException("Dumper missing from the class loader");
        String location = path.contains("!/") ? "apk" : "extracted";
        try (FileOutputStream out = openFileOutput("fixture-dumper-location", MODE_PRIVATE)) {
            out.write(location.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot record the resolved dumper location", e);
        }
        File reports = new File(getFilesDir(), "reports");
        NativeEngineInit.init(dumperContext(), reports.getPath(), true, false);
        if (getIntent().getBooleanExtra("crash", false) && claimCrashRequest()) {
            System.loadLibrary("fixture_crash");
            triggerNativeCrash();
        } else {
            Log.i("FTNativeCrashFixture", "Restarted with reports in " + reports);
        }
    }

    private boolean claimCrashRequest() {
        String run = getIntent().getStringExtra("crashRun");
        if (run == null) return true;
        // A restarted Activity can receive the same Intent after the native process dies.
        SharedPreferences requests = getSharedPreferences("crash-fixture", MODE_PRIVATE);
        if (run.equals(requests.getString("lastRun", null))) return false;
        if (!requests.edit().putString("lastRun", run).commit()) {
            throw new IllegalStateException("Cannot persist the fixture crash request");
        }
        return true;
    }

    private Context dumperContext() {
        Context app = getApplicationContext();
        String blocked = getIntent().getStringExtra("blockDumperDir");
        if (blocked == null) return app;
        // An installed APK is a regular file, so creating a child directory always fails.
        File regularFile = new File(app.getApplicationInfo().sourceDir);
        return new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return regularFile; }
            @Override public File getCodeCacheDir() {
                return "both".equals(blocked) ? regularFile : super.getCodeCacheDir();
            }
        };
    }
}
