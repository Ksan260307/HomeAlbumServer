package io.github.ksan260307.homealbum;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 写真や動画を、スマホの「写真」（アルバム名は「ホームアルバム」）に保存する */
final class Saver {
  private static final String FOLDER = "/ホームアルバム";

  static final class Item {
    final String url, name; final long time;
    Item(String url, String name, long time) { this.url = url; this.name = name; this.time = time; }
  }
  interface Says {
    void now(int at, int of, int percent);
    void done(int saved, int failed);
  }

  private final Context context;
  private final Says says;
  private final ExecutorService line = Executors.newSingleThreadExecutor();

  Saver(Context context, Says says) { this.context = context.getApplicationContext(); this.says = says; }

  void stop() { line.shutdownNow(); }

  void save(List<Item> items) {
    Work.begin(context);
    line.execute(() -> {
      int saved = 0, failed = 0;
      try {
        for (Item one : items) {
          if (fetch(one, saved + failed + 1, items.size()) || !Thread.currentThread().isInterrupted() && fetch(one, saved + failed + 1, items.size())) saved++; else failed++;     // 途切れたら、1 回だけやり直す
        }
      } finally {
        Work.end(context);
      }
      says.done(saved, failed);
    });
  }

  void save(byte[] data, String name) {
    Work.begin(context);
    line.execute(() -> {
      boolean good = false;
      try {
        good = store(new ByteArrayInputStream(data), name, System.currentTimeMillis(), null);
      } catch (IOException | RuntimeException bad) { /* 下で知らせる */ } finally { Work.end(context); }
      says.done(good ? 1 : 0, good ? 0 : 1);
    });
  }

  private interface Count { void add(long bytes); }

  private boolean fetch(Item one, int at, int of) {
    HttpURLConnection from = null;
    try {
      from = (HttpURLConnection) new URL(one.url).openConnection(Proxy.NO_PROXY);
      from.setConnectTimeout(10_000);
      from.setReadTimeout(120_000);                          // HEIC は、PC で JPEG に直すのを待つ
      from.setInstanceFollowRedirects(false);
      if (from.getResponseCode() != 200) return false;
      long whole = from.getContentLengthLong();
      long[] got = {0, -1};
      says.now(at, of, 0);
      boolean good = store(from.getInputStream(), one.name, one.time, bytes -> {
        got[0] += bytes;
        int percent = whole > 0 ? (int) (got[0] * 100 / whole) : 0;
        if (percent / 5 != got[1]) { got[1] = percent / 5; says.now(at, of, percent); }
      });
      return good;
    } catch (IOException | RuntimeException bad) {
      return false;
    } finally {
      if (from != null) from.disconnect();
    }
  }

  /** ファイルの日付を PC と同じにする。撮った日が入っていない写真（LINE の写真など）も、写真アプリで元の日付の所に並ぶ */
  private static void date(ContentResolver box, Uri spot, long time) {
    try (Cursor row = box.query(spot, new String[] {MediaStore.MediaColumns.DATA}, null, null, null)) {
      if (row != null && row.moveToFirst() && row.getString(0) != null) new File(row.getString(0)).setLastModified(time);
    } catch (RuntimeException no) { /* 替えられない機種では、保存した日のまま */ }
  }

  /** 書き終わるまでは、ほかのアプリから見えない形で置く。途中で失敗したら残さない */
  private boolean store(InputStream in, String name, long time, Count count) throws IOException {
    ContentResolver box = context.getContentResolver();
    String end = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT), type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(end);
    if (type == null) type = "application/octet-stream";
    boolean photo = type.startsWith("image/"), movie = type.startsWith("video/");
    ContentValues card = new ContentValues();
    card.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    card.put(MediaStore.MediaColumns.MIME_TYPE, type);
    card.put(MediaStore.MediaColumns.RELATIVE_PATH, (photo ? "Pictures" : movie ? "Movies" : "Download") + FOLDER);
    card.put(MediaStore.MediaColumns.IS_PENDING, 1);
    Uri shelf = photo ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI : movie ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
    Uri spot = null;
    boolean good = false;
    try (InputStream from = in) {
      spot = box.insert(shelf, card);
      if (spot == null) return false;
      try (OutputStream to = box.openOutputStream(spot)) {
        if (to == null) return false;
        byte[] part = new byte[65536];
        for (int n; (n = from.read(part)) > 0; ) {
          if (Thread.currentThread().isInterrupted()) return false;
          to.write(part, 0, n);
          if (count != null) count.add(n);
        }
      }
      if (time > 0) date(box, spot, time);
      ContentValues ready = new ContentValues();
      ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
      good = box.update(spot, ready, null, null) > 0;
      return good;
    } finally {
      if (!good && spot != null) box.delete(spot, null, null);
    }
  }
}
