package io.github.ksan260307.homealbum;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 画面は、PC のホームアルバムのページをそのまま見せる。ここでは、PC をさがしてつなぐことと、
 * ページのブラウザではできないこと（「写真」への保存、ほかのアプリからの共有、印刷、画面をつけたまま）を受け持つ。
 * 開くのは、つないだ PC のページだけ（ほかの場所への移動は全部断る）。ページとの受け渡しは public/native.js。
 */
public class MainActivity extends Activity {
  private static final int PICK = 1, MANY = 500;
  private static final long AWAY = 60_000;
  private static final int SAVE_MOST = 200 * 1024 * 1024;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ExecutorService line = Executors.newSingleThreadExecutor();
  private FrameLayout root;
  private View connect;
  private TextView words;
  private Button first, second, third;
  private WebView web;
  private Saver saver;
  private String base = "";                                    // いま見せている PC（http://192.168.0.2:8080）。JS の側からも読む
  private String wish = "";                                    // つながったら開く場所（/#/a/…）
  private boolean working, broken, loaded;
  private ValueCallback<Uri[]> picking;
  private final List<Uri> shared = Collections.synchronizedList(new ArrayList<>());
  private View full;
  private WebChromeClient.CustomViewCallback fullEnd;
  private long left;                                           // 画面を離れた時刻
  private int jobs;                                            // ページが送っている途中の数

  // ───────── 画面の用意 ─────────

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    saver = new Saver(this, new Saver.Says() {
      public void now(int at, int of, int percent) { tell("saving", "at", at, "of", of, "percent", percent); }
      public void done(int saved, int failed) { tell("saved", "saved", saved, "failed", failed); }
    });
    root = new FrameLayout(this);
    connect = getLayoutInflater().inflate(R.layout.connect, root, false);
    words = connect.findViewById(R.id.words);
    first = connect.findViewById(R.id.first);
    second = connect.findViewById(R.id.second);
    third = connect.findViewById(R.id.third);
    third.setOnClickListener(v -> typeIn());
    web = page();
    root.addView(web);
    root.addView(connect);
    setContentView(root);
    paint();
    if (state != null) wish = state.getString("wish", "");
    else take(getIntent());
    if (key().isEmpty()) welcome(); else join();
  }

  /** 昼と夜の色。画面を作り直すと、スライドショーや送っている途中のものが切れるので、色だけを塗り直す */
  private void paint() {
    int bg = getColor(R.color.bg), text = getColor(R.color.text);
    boolean day = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
    int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    View top = getWindow().getDecorView();
    top.setSystemUiVisibility(day ? top.getSystemUiVisibility() | light : top.getSystemUiVisibility() & ~light);
    getWindow().setBackgroundDrawable(new ColorDrawable(bg));
    getWindow().setStatusBarColor(bg);
    getWindow().setNavigationBarColor(bg);
    web.setBackgroundColor(bg);
    connect.setBackgroundColor(bg);
    words.setTextColor(text);
    connect.<TextView>findViewById(R.id.name).setTextColor(text);
    second.setTextColor(text);
    second.setBackground(getDrawable(R.drawable.sub_button));
    third.setTextColor(getColor(R.color.accent));
  }
  @Override public void onConfigurationChanged(Configuration now) {
    super.onConfigurationChanged(now);
    setTheme(R.style.App);
    paint();
  }

  private WebView page() {
    WebView made = new WebView(this);
    made.setBackgroundColor(getColor(R.color.bg));
    WebSettings s = made.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setGeolocationEnabled(false);
    s.setUseWideViewPort(true);
    s.setSupportZoom(true);                                     // 指で拡大すると、ページが元の画質に切り替える
    s.setBuiltInZoomControls(true);
    s.setDisplayZoomControls(false);
    s.setMediaPlaybackRequiresUserGesture(false);               // スライドショーの動画と音楽
    made.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);      // 画面を消しても、送っている途中で止められないように
    made.setWebViewClient(new Client());
    made.setWebChromeClient(new Chrome());
    made.addJavascriptInterface(new Bridge(), "HomeAlbumApp");
    made.setDownloadListener((url, agent, disposition, type, size) -> {
      Uri u = Uri.parse(url);
      String path = u.isHierarchical() ? u.getQueryParameter("path") : null;
      if (!ours(u) || path == null) { tell("toast", "text", "このファイルは保存できません", "error", true); return; }
      saver.save(Collections.singletonList(new Saver.Item(url, path.substring(path.lastIndexOf('/') + 1), 0)));
    });
    return made;
  }

  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putString("wish", loaded ? spot(web.getUrl()) : wish);
  }
  /** いま開いている場所。つなぎ直したあとに、同じ所を開く */
  private String spot(String url) { return url != null && !base.isEmpty() && url.startsWith(base + "/") ? url.substring(base.length()) : ""; }

  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); take(i); }
  @Override protected void onResume() {
    super.onResume();
    web.onResume();
    if (broken && !working) join();                             // 家に帰ってきてから開き直したときは、ひとりでにつなぐ
    else if (loaded && jobs == 0 && SystemClock.elapsedRealtime() - left > AWAY) check();      // 離れているあいだに、よその Wi-Fi に移っているかもしれない
  }
  @Override protected void onPause() { left = SystemClock.elapsedRealtime(); if (jobs == 0) web.onPause(); super.onPause(); }
  @Override protected void onDestroy() {
    line.shutdownNow();
    saver.stop();
    ui.removeCallbacksAndMessages(null);
    web.destroy();
    Work.clear(this);
    super.onDestroy();
  }

  @Override public void onBackPressed() {
    if (connect.getVisibility() == View.VISIBLE || !loaded) { moveTaskToBack(true); return; }
    web.evaluateJavascript("window.onNativeBack ? onNativeBack() : 'back'", said -> {
      if ("\"done\"".equals(said)) return;
      if (full != null) new Chrome().onHideCustomView();
      else if (!"\"exit\"".equals(said) && web.canGoBack()) web.goBack();
      else moveTaskToBack(true);
    });
  }

  // ───────── PC につなぐ ─────────

  private SharedPreferences pc() { return getSharedPreferences("pc", MODE_PRIVATE); }
  private String key() { return pc().getString("key", ""); }

  private void panel(boolean busy, String text, String one, Runnable onOne, String two, Runnable onTwo) {
    working = busy;
    connect.setVisibility(View.VISIBLE);
    words.setText(text);
    connect.findViewById(R.id.spin).setVisibility(busy ? View.VISIBLE : View.GONE);
    button(first, one, onOne);
    button(second, two, onTwo);
    third.setVisibility(busy ? View.GONE : View.VISIBLE);
  }
  private static void button(Button b, String text, Runnable go) {
    b.setVisibility(text == null ? View.GONE : View.VISIBLE);
    b.setText(text);
    b.setOnClickListener(go == null ? null : v -> go.run());
  }

  private void welcome() {
    panel(false, "家の PC にある写真や動画を、このスマホで見られます。\n\nPC と同じ Wi-Fi につないでから、押してください。", "ホームアルバムをさがす", this::search, null, null);
  }

  /** 前につないだ PC に、知っている番地の順でつなぐ */
  private void join() {
    String key = key(), at = pc().getString("at", "");
    broken = false;
    panel(true, "つないでいます…", null, null, null, null);
    long began = System.currentTimeMillis();
    ui.postDelayed(() -> { if (working && System.currentTimeMillis() - began >= 5900) words.setText("PC の返事を待っています…\nPC で始まるまで、少しかかることがあります。"); }, 6000);
    line.execute(() -> {
      try {
        Album found = Album.reach(Album.places(at), key);
        show(() -> enter(found));
      } catch (Album.Busy wait) {
        show(() -> lost(wait.getMessage().isEmpty() ? "PC の準備を待っています。少ししてから、もう一度つないでください。" : wait.getMessage()));
      } catch (IOException away) {
        show(() -> lost("PC につながりません。\n\n・PC が起きていて、ホームアルバムが動いているか\n・このスマホが、家の Wi-Fi につながっているか\n\nを確かめてください。"));
      }
    });
  }
  private void lost(String text) {
    broken = true;
    panel(false, text, "もう一度つなぐ", this::join, "さがし直す", this::search);
  }
  private void show(Runnable go) { ui.post(() -> { if (!isFinishing() && !isDestroyed()) go.run(); }); }

  /** 同じ Wi-Fi の中をさがす。よその Wi-Fi を勝手に調べないように、ボタンを押したときだけ */
  private void search() {
    List<String> own = wifi();
    if (own.isEmpty()) { missed("Wi-Fi につながっていません。\nPC と同じ Wi-Fi につないでから、もう一度押してください。"); return; }
    panel(true, "同じ Wi-Fi の中をさがしています…", null, null, null, null);
    List<String> known = Album.places(pc().getString("at", ""));
    line.execute(() -> {
      List<Album> found;
      try { found = Album.search(own, known); } catch (Album.Busy wait) {
        show(() -> missed(wait.getMessage().isEmpty() ? "PC の準備を待っています。少ししてから、もう一度さがしてください。" : wait.getMessage()));
        return;
      } catch (IOException none) { found = Collections.emptyList(); }
      List<Album> all = found;
      show(() -> {
        if (all.isEmpty()) missed("見つかりませんでした。\n\n・PC でホームアルバムが動いているか\n・このスマホが、PC と同じ Wi-Fi につながっているか\n\nを確かめてください。");
        else if (all.size() == 1) meet(all.get(0));
        else {
          String[] names = new String[all.size()];
          for (int i = 0; i < names.length; i++) names[i] = all.get(i).name + "（" + all.get(i).place + "）";
          new AlertDialog.Builder(this).setTitle("どの PC につなぎますか？").setItems(names, (d, i) -> meet(all.get(i))).setOnCancelListener(d -> missed("つなぐのをやめました。")).show();
        }
      });
    });
  }
  private void missed(String text) {
    if (key().isEmpty()) panel(false, text, "もう一度さがす", this::search, null, null);
    else panel(false, text, "もう一度さがす", this::search, "前の PC につなぐ", this::join);
  }

  /** このスマホの Wi-Fi（か有線）の番地。モバイル通信と VPN の側は、さがさない */
  private List<String> wifi() {
    List<String> made = new ArrayList<>();
    ConnectivityManager net = getSystemService(ConnectivityManager.class);
    for (Network one : net.getAllNetworks()) {
      NetworkCapabilities can = net.getNetworkCapabilities(one);
      LinkProperties link = net.getLinkProperties(one);
      if (can == null || link == null || can.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
          || !can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
      for (LinkAddress at : link.getLinkAddresses()) {
        if (at.getAddress() instanceof Inet4Address && !Album.clean(at.getAddress().getHostAddress()).isEmpty()) made.add(at.getAddress().getHostAddress());
      }
    }
    return made;
  }

  private void typeIn() {
    EditText box = new EditText(this);
    box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    box.setHint("192.168.0.2:8080");
    box.setSingleLine();
    FrameLayout room = new FrameLayout(this);
    int side = (int) (22 * getResources().getDisplayMetrics().density);
    room.setPadding(side, side / 3, side, 0);
    room.addView(box);
    new AlertDialog.Builder(this).setTitle("PC のアドレス").setMessage("PC の黒い画面か、管理画面に出ているアドレスを入れてください。").setView(room)
        .setNegativeButton("やめる", null).setPositiveButton("つなぐ", (d, w) -> {
          String place = Album.clean(box.getText().toString());
          if (place.isEmpty()) { missed("アドレスは「192.168.0.2:8080」のように入れてください。\n家の中と Tailscale のアドレスだけが使えます。"); return; }
          panel(true, "つないでいます…", null, null, null, null);
          line.execute(() -> {
            try { Album found = Album.hello(place); show(() -> meet(found)); }
            catch (Album.Busy wait) { show(() -> missed(wait.getMessage().isEmpty() ? "PC の準備を待っています。少ししてから、もう一度試してください。" : wait.getMessage())); }
            catch (IOException no) { show(() -> missed(place + " に、ホームアルバムが見つかりませんでした。\nPC のホームアルバムが古いときは、起動し直してから試してください。")); }
          });
        }).show();
  }

  /** さがして見つけた相手。前と違う PC なら、たずねてから替える */
  private void meet(Album found) {
    if (key().isEmpty() || key().equals(found.key)) { enter(found); return; }
    missed("前とは別のホームアルバムが見つかりました。");
    new AlertDialog.Builder(this).setTitle("別の PC につなぎますか？").setMessage("「" + found.name + "」（" + found.place + "）は、前につないだ PC とは別のホームアルバムです。自分の家の PC だと分かるときだけ、つないでください。")
        .setNegativeButton("やめる", null).setPositiveButton("つなぐ", (d, w) -> { pc().edit().clear().apply(); wish = ""; enter(found); }).show();
  }

  private void enter(Album found) {
    List<String> places = Album.places(found.direct() ? found.place : "", found.at, found.place, pc().getString("at", ""));
    pc().edit().putString("key", found.key).putString("name", found.name).putString("at", String.join(",", places.subList(0, Math.min(6, places.size())))).apply();
    String now = "http://" + found.place;
    working = broken = false;
    if (loaded && now.equals(base)) { connect.setVisibility(View.GONE); return; }      // 前のページが、そのまま使える
    base = now;
    loaded = false;
    web.loadUrl(base + (wish.startsWith("/") ? wish : "/"));
    wish = "";
  }

  /** ページが PC と話せなくなったとき。番地が変わっていれば、新しい番地で同じ場所を開き直す */
  private void check() {
    if (working || base.isEmpty()) return;
    working = true;
    String key = key(), at = pc().getString("at", ""), now = base.substring(7);
    line.execute(() -> {
      try {
        Album found = Album.reach(Album.places(now, at), key);
        show(() -> {
          working = false;
          if (found.place.equals(now)) return;
          wish = spot(web.getUrl());
          enter(found);
        });
      } catch (IOException away) {
        show(() -> { working = false; if (jobs > 0) return; wish = spot(web.getUrl()); loaded = false; join(); });
      }
    });
  }

  private boolean ours(Uri u) { return !base.isEmpty() && u != null && (u.getScheme() + "://" + u.getEncodedAuthority()).equals(base); }

  // ───────── ほかのアプリからの共有 ─────────

  private void take(Intent i) {
    if (i == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
    List<Uri> got = new ArrayList<>();
    try {
      if (Intent.ACTION_SEND.equals(i.getAction())) got.add(i.getParcelableExtra(Intent.EXTRA_STREAM));
      else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) { List<Uri> many = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (many != null) got.addAll(many); }
      else return;
    } catch (RuntimeException unreadable) { /* 読めない形は無視する */ }
    got.removeIf(u -> !foreign(u));
    setIntent(new Intent(this, MainActivity.class));
    shared.clear();
    shared.addAll(got.subList(0, Math.min(MANY, got.size())));
    if (got.isEmpty()) tell("toast", "text", "写真や動画が入っていない共有でした", "error", true);
    else if (got.size() > MANY) tell("toast", "text", "多すぎるので、はじめの " + MANY + " 件だけを受け取りました", "error", true);
    tell("shared");
  }
  /** ほかのアプリが貸してくれたものだけを通す。このアプリ自身のファイルを指すものは送らない */
  private boolean foreign(Uri u) { return u != null && ContentResolver.SCHEME_CONTENT.equals(u.getScheme()) && u.getAuthority() != null && !u.getAuthority().contains(getPackageName()); }

  @Override protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code != PICK || picking == null) return;
    List<Uri> got = new ArrayList<>();
    if (result == RESULT_OK && data != null) {
      ClipData many = data.getClipData();
      if (many != null) for (int i = 0; i < many.getItemCount(); i++) got.add(many.getItemAt(i).getUri());
      else got.add(data.getData());
      got.removeIf(u -> !foreign(u));
    }
    picking.onReceiveValue(got.isEmpty() ? null : got.toArray(new Uri[0]));
    picking = null;
  }

  // ───────── ページへの知らせ ─────────

  /** ページの onNativeApp(event, {…}) を呼ぶ。more は、名前と値の順 */
  private void tell(String event, Object... more) {
    JSONObject data = new JSONObject();
    try { for (int i = 0; i < more.length; i += 2) data.put((String) more[i], more[i + 1]); } catch (JSONException never) { return; }
    ui.post(() -> { if (loaded && !isDestroyed()) web.evaluateJavascript("window.onNativeApp && onNativeApp(" + JSONObject.quote(event) + "," + data + ")", null); });
  }

  /** ページから呼ぶ道具（window.HomeAlbumApp）。ページとは別の列で動く */
  class Bridge {
    /** [{url, name, mtime}]。url は、つないだ PC の /api/file だけ */
    @JavascriptInterface public void save(String json) {
      List<Saver.Item> items = new ArrayList<>();
      try {
        JSONArray all = new JSONArray(json);
        for (int i = 0; i < all.length(); i++) {
          JSONObject one = all.getJSONObject(i);
          if (one.getString("url").startsWith("/api/file?")) items.add(new Saver.Item(base + one.getString("url"), one.getString("name"), one.optLong("mtime")));
        }
      } catch (JSONException bad) { /* 下で知らせる */ }
      if (items.isEmpty()) tell("toast", "text", "保存できませんでした", "error", true); else saver.save(items);
    }
    @JavascriptInterface public void saveData(String name, String data) {
      if (data.length() == 0 || data.length() > SAVE_MOST) { tell("toast", "text", "保存できませんでした", "error", true); return; }
      saver.save(Base64.decode(data, Base64.DEFAULT), name);
    }
    /** ページが写真を送っているあいだ true */
    @JavascriptInterface public void busy(boolean on) {
      ui.post(() -> {
        if (on) { jobs++; Work.begin(MainActivity.this); } else if (jobs > 0) { jobs--; Work.end(MainActivity.this); }
      });
    }
    @JavascriptInterface public void keepOn(boolean on) {
      ui.post(() -> { if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); });
    }
    @JavascriptInterface public void print(String title, double wide, double high) { ui.post(() -> MainActivity.this.print(title, wide, high)); }
    @JavascriptInterface public int sharedCount() { return shared.size(); }
    @JavascriptInterface public void dropShared() { shared.clear(); }
    @JavascriptInterface public void lost() { ui.post(() -> check()); }
    @JavascriptInterface public void reload() { ui.post(() -> web.reload()); }
    /** つなぐ PC を変える。さがして見つかるまでは、今の PC を覚えておく */
    @JavascriptInterface public void change() {
      ui.post(() -> {
        wish = "";
        panel(false, "いまは「" + pc().getString("name", "") + "」（" + base.substring(Math.min(7, base.length())) + "）につながっています。", "ホームアルバムをさがす", MainActivity.this::search, "いまのままにする", MainActivity.this::join);
      });
    }
  }

  // ───────── 印刷 ─────────

  private void print(String title, double wide, double high) {
    PrintAttributes.Builder wanted = new PrintAttributes.Builder().setMinMargins(PrintAttributes.Margins.NO_MARGINS);
    if (wide > 0 && high > 0) wanted.setMediaSize(paper(wide, high));
    PrintDocumentAdapter inner = web.createPrintDocumentAdapter(title);
    try {
      getSystemService(PrintManager.class).print(title, new PrintDocumentAdapter() {
        @Override public void onStart() { inner.onStart(); }
        @Override public void onLayout(PrintAttributes before, PrintAttributes now, CancellationSignal stop, LayoutResultCallback back, Bundle more) { inner.onLayout(before, now, stop, back, more); }
        @Override public void onWrite(PageRange[] pages, ParcelFileDescriptor to, CancellationSignal stop, WriteResultCallback back) { inner.onWrite(pages, to, stop, back); }
        @Override public void onFinish() { inner.onFinish(); web.evaluateJavascript("window.dispatchEvent(new Event('afterprint'))", null); }
      }, wanted.build());
    } catch (RuntimeException none) { tell("toast", "text", "このスマホでは印刷できません", "error", true); }
  }
  /** 大きさ（mm）から、プリンターに通じる用紙の名前をさがす */
  private static PrintAttributes.MediaSize paper(double wide, double high) {
    PrintAttributes.MediaSize[] known = {PrintAttributes.MediaSize.ISO_A4, PrintAttributes.MediaSize.ISO_A5, PrintAttributes.MediaSize.ISO_A3, PrintAttributes.MediaSize.JIS_B5,
        PrintAttributes.MediaSize.JPN_HAGAKI, PrintAttributes.MediaSize.NA_INDEX_4X6, PrintAttributes.MediaSize.NA_LETTER};
    int w = (int) Math.round(Math.min(wide, high) / 25.4 * 1000), h = (int) Math.round(Math.max(wide, high) / 25.4 * 1000);
    PrintAttributes.MediaSize made = new PrintAttributes.MediaSize("photo_" + w + "x" + h, Math.round(Math.min(wide, high)) + "×" + Math.round(Math.max(wide, high)) + "mm", w, h);
    for (PrintAttributes.MediaSize one : known) if (Math.abs(one.getWidthMils() - w) < 40 && Math.abs(one.getHeightMils() - h) < 40) made = one;
    return wide > high ? made.asLandscape() : made.asPortrait();
  }

  // ───────── ページの見張り ─────────

  class Client extends WebViewClient {
    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return !ours(r.getUrl()); }

    @Override public void onPageStarted(WebView v, String url, Bitmap icon) { bad = false; }
    private boolean bad;

    @Override public void onPageFinished(WebView v, String url) {
      if (bad || working || base.isEmpty() || !url.startsWith(base + "/")) return;
      loaded = true;
      if (broken) return;
      connect.setVisibility(View.GONE);
      tell("shared");
    }
    @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
      if (!r.isForMainFrame() || !ours(r.getUrl())) return;
      bad = true;
      loaded = false;
      wish = spot(r.getUrl().toString());
      lost("PC のページを開けませんでした。");
    }
    /** 大きな写真でメモリが足りなくなったとき。アプリごと落とさず、同じ場所を開き直す */
    @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail why) {
      wish = spot(v.getUrl());
      loaded = false;
      while (jobs > 0) { jobs--; Work.end(MainActivity.this); }
      root.removeView(v);
      v.destroy();
      web = page();
      root.addView(web, 0);
      join();
      return true;
    }
  }

  class Chrome extends WebChromeClient {
    @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> back, FileChooserParams how) {
      if (picking != null) picking.onReceiveValue(null);
      picking = null;
      if (!shared.isEmpty() && !audio(how)) {                   // 共有で受け取った写真を、選んだことにして渡す
        Uri[] all = shared.toArray(new Uri[0]);
        shared.clear();
        back.onReceiveValue(all);
        return true;
      }
      Intent pick = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, how.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
      if (audio(how)) pick.setType("audio/*"); else pick.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/*", "video/*"});
      try { startActivityForResult(pick, PICK); } catch (ActivityNotFoundException none) { tell("toast", "text", "写真を選ぶ画面を開けませんでした", "error", true); return false; }
      picking = back;
      return true;
    }
    private boolean audio(FileChooserParams how) { for (String type : how.getAcceptTypes()) if (type.startsWith("audio/")) return true; return false; }

    @Override public void onShowCustomView(View v, CustomViewCallback end) {
      if (full != null) { end.onCustomViewHidden(); return; }
      full = v;
      fullEnd = end;
      v.setBackgroundColor(0xFF000000);
      root.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
      bars(false);
    }
    @Override public void onHideCustomView() {
      if (full == null) return;
      root.removeView(full);
      full = null;
      bars(true);
      CustomViewCallback end = fullEnd;
      fullEnd = null;
      end.onCustomViewHidden();
    }
  }

  private static final int HIDE = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
      | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
  private void bars(boolean on) {
    View top = getWindow().getDecorView();
    int now = top.getSystemUiVisibility();                      // 上の帯の文字の色は、そのまま残す
    top.setSystemUiVisibility(on ? now & ~HIDE : now | HIDE);
    WindowManager.LayoutParams how = getWindow().getAttributes();
    how.layoutInDisplayCutoutMode = on ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
    getWindow().setAttributes(how);
  }
}
