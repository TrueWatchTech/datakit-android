package com.ft.fixture.nativecompat;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class RemoteService extends Service {
    @Override public int onStartCommand(Intent request, int flags, int startId) {
        if (request != null) Host.start(this, "remote", request);
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
