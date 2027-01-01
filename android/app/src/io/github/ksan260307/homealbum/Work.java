package io.github.ksan260307.homealbum;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** 写真を送っているあいだと保存しているあいだだけ動き、画面を消しても止められないようにする */
public class Work extends Service {
  private static final String CHANNEL = "work";
  private static final int NOTE = 1;
  private static final long MOST = 3 * 60 * 60 * 1000L;       // 終わりの知らせが届かなかったときのための、眠らせない時間の上限
  private static int jobs;
  private PowerManager.WakeLock awake;
  private WifiManager.WifiLock wifi;

  /** 仕事を 1 つ始める。終わったら必ず end を呼ぶ */
  static synchronized void begin(Context from) {
    if (jobs++ > 0) return;
    try { from.startForegroundService(new Intent(from, Work.class)); } catch (RuntimeException behind) { /* 画面の外からは始められない。送るのは、そのまま続ける */ }
  }
  static synchronized void end(Context from) {
    if (jobs == 0 || --jobs > 0) return;
    try { from.startService(new Intent(from, Work.class)); } catch (RuntimeException notRunning) { /* 始められていなければ、片づけるものもない */ }
  }
  /** 画面を閉じたとき。画面の中で送っていたものは、いっしょに終わっている */
  static synchronized void clear(Context from) {
    jobs = 0;
    from.stopService(new Intent(from, Work.class));
  }

  @Override public int onStartCommand(Intent i, int flags, int id) {
    NotificationManager notes = getSystemService(NotificationManager.class);
    notes.createNotificationChannel(new NotificationChannel(CHANNEL, "写真のやりとり", NotificationManager.IMPORTANCE_LOW));
    PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    // 始めてと頼まれたら、すぐ終わるときでも、必ず 1 度は知らせを出す決まり
    startForeground(NOTE, new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.mark).setContentTitle("写真をやりとりしています")
        .setContentText("終わるまで、アプリを閉じないでください").setContentIntent(open).setOngoing(true).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    synchronized (Work.class) { if (jobs == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY; } }
    if (awake == null) {
      awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homealbum:work");
      awake.acquire(MOST);
      wifi = getApplicationContext().getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "homealbum:work");
      wifi.acquire();
    }
    return START_NOT_STICKY;
  }

  @Override public void onDestroy() {
    if (awake != null && awake.isHeld()) awake.release();
    if (wifi != null && wifi.isHeld()) wifi.release();
    super.onDestroy();
  }
  @Override public IBinder onBind(Intent i) { return null; }
}
