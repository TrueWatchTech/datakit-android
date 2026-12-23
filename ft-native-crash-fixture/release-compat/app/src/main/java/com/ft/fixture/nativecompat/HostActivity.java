package com.ft.fixture.nativecompat;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public class HostActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        handle(getIntent());
    }
    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handle(intent);
    }
    private void handle(Intent intent) {
        String op = intent.getStringExtra("op");
        if (op == null) return;
        boolean race = "race".equals(op);
        boolean remote = "remote".equals(intent.getStringExtra("role"));
        if (race || remote) {
            Intent service = new Intent(this, RemoteService.class);
            service.putExtras(intent);
            startService(service);
        }
        if (race || !remote) Host.start(this, "main", intent);
    }
}
