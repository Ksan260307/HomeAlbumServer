package io.github.ksan260307.homealbum;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PC で動いているホームアルバムをさがし、本物かを確かめる（相手は lib/hello.js）。
 * 番地が合っていても、鍵の印が合わなければ別の相手とみなす。よその Wi-Fi の、同じ番地の機器にはつながない。
 */
final class Album {
  static final int PORT = 8080;
  private static final Pattern PLACE = Pattern.compile("(?:http://)?(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?::(\\d{1,5}))?(?:/.*)?");
  private static final int KNOCK = 2500, TOUCH = 700;
  private static final int WAIT = 45_000;                    // サーバーのスマホが取り次ぐときは、PC で始まるのを待つことがある

  final String place, name, key, at;

  private Album(String place, String name, String key, String at) { this.place = place; this.name = name; this.key = key; this.at = at; }

  /** 返事はあったが、いまは使えない（サーバーのスマホが、PC を待っているときなど）。words は相手の説明 */
  static final class Busy extends IOException { Busy(String words) { super(words); } }

  /** 家の中か Tailscale の番地だけを 192.168.0.2:8080 の形にする。ほかは空 */
  static String clean(String text) {
    Matcher m = PLACE.matcher(text == null ? "" : text.trim());
    if (!m.matches()) return "";
    int[] n = new int[4];
    for (int i = 0; i < 4; i++) if ((n[i] = Integer.parseInt(m.group(i + 1))) > 255) return "";
    int port = m.group(5) == null ? PORT : Integer.parseInt(m.group(5));
    boolean home = n[0] == 10 || n[0] == 172 && n[1] >= 16 && n[1] < 32 || n[0] == 192 && n[1] == 168, tail = n[0] == 100 && n[1] >= 64 && n[1] < 128;
    return port > 0 && port < 65536 && (home || tail) ? n[0] + "." + n[1] + "." + n[2] + "." + n[3] + ":" + port : "";
  }

  /** , で区切った番地を、正しいものだけ、重なりなしで */
  static List<String> places(String... lists) {
    LinkedHashSet<String> made = new LinkedHashSet<>();
    for (String list : lists) for (String one : (list == null ? "" : list).split(",")) if (!clean(one).isEmpty()) made.add(clean(one));
    return new ArrayList<>(made);
  }

  /** place の相手に名乗らせ、印を確かめる */
  static Album hello(String place) throws IOException {
    byte[] dice = new byte[16];
    new SecureRandom().nextBytes(dice);
    StringBuilder ask = new StringBuilder();
    for (byte b : dice) ask.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
    HttpURLConnection line = (HttpURLConnection) new URL("http://" + place + "/api/hello?ask=" + ask).openConnection(Proxy.NO_PROXY);
    try {
      line.setConnectTimeout(KNOCK);
      line.setReadTimeout(WAIT);
      line.setInstanceFollowRedirects(false);
      line.setUseCaches(false);
      int status = line.getResponseCode();
      String text = read(status < 400 ? line.getInputStream() : line.getErrorStream());
      if (status == 503) throw new Busy(text.startsWith("<") ? "" : text);
      if (status != 200 || !"home-album".equals(pick(text, "app"))) throw new IOException("ホームアルバムではない");
      String key = pick(text, "key");
      Signature seal = Signature.getInstance("SHA256withECDSA");
      seal.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key))));
      seal.update(("home-album hello\n" + ask).getBytes(StandardCharsets.UTF_8));
      if (!seal.verify(Base64.getDecoder().decode(pick(text, "proof")))) throw new IOException("印が合わない");
      return new Album(place, pick(text, "name"), key, pick(text, "at"));
    } catch (GeneralSecurityException | IllegalArgumentException bad) {
      throw new IOException(bad);
    } finally {
      line.disconnect();
    }
  }

  private static String read(InputStream in) throws IOException {
    if (in == null) return "";
    try (InputStream from = in) {
      ByteArrayOutputStream made = new ByteArrayOutputStream();
      byte[] part = new byte[4096];
      for (int n; (n = from.read(part)) > 0 && made.size() < 65536; ) made.write(part, 0, n);
      return new String(made.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  private static String pick(String json, String name) {
    Matcher m = Pattern.compile("\"" + name + "\":\"([^\"\\\\]{0,2000})\"").matcher(json);
    return m.find() ? m.group(1) : "";
  }

  /**
   * 知っている番地のどこかに、key の持ち主がいるか。同時にたずね、先に答えた所を使う。
   * 少しだけ待って、PC に直接つながるなら、そちらを選ぶ（取り次ぎより速い）
   */
  static Album reach(Collection<String> places, String key) throws IOException {
    Map<String, Album> found = gather(places, key);
    if (found.isEmpty()) throw new IOException("だれも答えない");
    return found.values().iterator().next();
  }

  /** 答えた相手を、鍵ごとに 1 つ。key が空なら、だれでもよい */
  private static Map<String, Album> gather(Collection<String> places, String key) throws IOException {
    Map<String, Album> found = new LinkedHashMap<>();
    if (places.isEmpty()) return found;
    ExecutorService hands = Executors.newFixedThreadPool(Math.min(places.size(), 16));
    CompletionService<Album> back = new ExecutorCompletionService<>(hands);
    Busy busy = null;
    try {
      for (String place : places) back.submit(() -> hello(place));
      long until = Long.MAX_VALUE;
      for (int left = places.size(); left > 0; left--) {
        Future<Album> next = until == Long.MAX_VALUE ? back.take() : back.poll(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS);
        if (next == null) break;
        try {
          Album one = next.get();
          if (!key.isEmpty() && !key.equals(one.key)) continue;
          Album had = found.get(one.key);
          if (had == null || !had.direct() && one.direct()) found.put(one.key, one);
          if (!key.isEmpty() && one.direct()) break;
          if (until == Long.MAX_VALUE) until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200);
        } catch (ExecutionException no) {
          if (no.getCause() instanceof Busy) busy = (Busy) no.getCause();
        }
      }
    } catch (InterruptedException stop) {
      Thread.currentThread().interrupt();
      throw new IOException(stop);
    } finally {
      hands.shutdownNow();
    }
    if (found.isEmpty() && busy != null) throw busy;
    return found;
  }

  /** PC に直接つながる番地か（サーバーのスマホの取り次ぎではなく） */
  boolean direct() { return places(at).contains(place); }

  /** 同じ Wi-Fi の中で、ホームアルバムの番号が開いている機器をさがし、名乗らせる。own は自分の番地（192.168.0.5） */
  static List<Album> search(Collection<String> own, Collection<String> known) throws IOException {
    LinkedHashSet<String> doors = new LinkedHashSet<>(known), open = new LinkedHashSet<>();
    for (String me : own) {
      String near = me.substring(0, me.lastIndexOf('.') + 1);
      for (int i = 1; i < 255; i++) if (!(near + i).equals(me) && !clean(near + i).isEmpty()) doors.add(near + i + ":" + PORT);
    }
    ExecutorService hands = Executors.newFixedThreadPool(64);
    try {
      List<Future<String>> all = new ArrayList<>();
      for (String door : doors) all.add(hands.submit(() -> {
        int colon = door.indexOf(':');
        try (Socket line = new Socket(Proxy.NO_PROXY)) {
          line.connect(new InetSocketAddress(door.substring(0, colon), Integer.parseInt(door.substring(colon + 1))), TOUCH);
          return door;
        } catch (IOException closed) { return null; }
      }));
      for (Future<String> one : all) { String door = one.get(); if (door != null) open.add(door); }
    } catch (InterruptedException stop) {
      Thread.currentThread().interrupt();
      throw new IOException(stop);
    } catch (ExecutionException never) {
      throw new IOException(never);
    } finally {
      hands.shutdownNow();
    }
    List<Album> made = new ArrayList<>();
    for (Album one : gather(open, "").values()) {
      if (!one.direct()) try { one = reach(places(one.at), one.key); } catch (IOException onlyRelay) { /* 取り次ぎのまま使う */ }
      made.add(one);
    }
    return made;
  }
}
