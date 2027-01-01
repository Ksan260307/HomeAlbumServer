# スマホアプリ（Android）1.0

家の PC で動いているホームアルバムを、スマホのアプリとして使うためのものです。Android 10 以上で動きます。
使い方は、ひとつ上の [README](../README.md) の「スマホのアプリ」にあります。

画面は PC のサーバーのページ（`public/`）をそのまま見せるので、ページを直せば、アプリを入れ直さなくても新しくなります。
アプリが受け持つのは、ページのブラウザではできないことだけです。

| 場所 | 中身 |
| --- | --- |
| `app/src/.../Album.java` | PC をさがす、本物かを確かめる（相手は `lib/hello.js`） |
| `app/src/.../MainActivity.java` | 画面、つなぎ直し、共有の受け取り、印刷 |
| `app/src/.../Saver.java` | 写真や動画を、スマホの「写真」に保存する |
| `app/src/.../Work.java` | 送る、保存するあいだだけ、画面を消しても続ける |
| `../public/native.js` | ページの側の受け渡し。ブラウザで開いたときは何もしない |

## 安全のきまり

- 開くのは、つないだ PC のページだけです。ほかの場所への移動は断ります。
- つなぐたびと、1 分以上離れて戻ったときに、PC が自分の鍵（`data/app-key.pem`）で付けた印を確かめます。よその Wi-Fi に同じ番地の機器があっても、つながりません。
- 家の中と Tailscale の番地だけを使います。Wi-Fi の中をさがすのは、ボタンを押したときだけです。

## 作り方と配り方

```powershell
python android/build_apk.py
```

`android/out/home-album-1.0.apk` ができます。要るものは `build_apk.py` の先頭にあります。
直して配るときは、`app/AndroidManifest.xml` の `versionCode` と `versionName` を上げてから作ります。

できたものは、機器パネルの「アプリを配る」に載せます（KikiPanel のフォルダーで）。もう一度載せても、QR コードは同じままです。

```powershell
python run.py --share ..\HomeAlbumServer\android\out\home-album-1.0.apk
```

署名の鍵は `E:\git\AndroidKeys\home-album` にあります。**なくすと、入れてあるアプリを新しい版にできません。人に渡さないでください。**
