// スマホアプリ (android/) の中で開いているときの、アプリとの受け渡し。ブラウザで開いたときは何もしない。
// http のページのブラウザではできないこと (写真アプリへの保存・画面をつけたまま・印刷など) を、アプリに頼む
const nativeApp = window.HomeAlbumApp || null;

// 写真・動画をスマホの「写真」に保存する。items: [{ url, name, mtime }]
function saveToPhone(items) {
  toast(`${items.length}件をスマホに保存しています…`, { duration: 0 });
  nativeApp.save(JSON.stringify(items));
}

// 編集した写真のように、この画面の中にしかないものを保存する
function saveBlobToPhone(blob, name) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      nativeApp.saveData(name, String(reader.result).split(',')[1] || '');
      resolve();
    };
    reader.onerror = () => reject(new Error('保存できませんでした'));
    reader.readAsDataURL(blob);
  });
}

// ---- ほかのアプリの「共有」で受け取った写真を、開いているフォルダに追加する ----

function updateShareBar() {
  if (!nativeApp) return;
  document.getElementById('shareBar')?.remove();
  const count = nativeApp.sharedCount();
  if (!count) return;
  const album = state.album;
  const bar = document.createElement('div');
  bar.className = 'selbar share-bar';
  bar.id = 'shareBar';
  const text = !album ? `${count}件を追加します。入れるアルバムを開いてください`
    : album.allowUpload ? `${count}件を、このフォルダに追加します` : 'このフォルダには追加できません。ほかのフォルダを開いてください';
  bar.innerHTML = `<span class="selcount">${esc(text)}</span>
    ${album && album.allowUpload ? `<button class="btn primary" data-share="add">${icon('upload')}ここに追加</button>` : ''}
    <button class="btn" data-share="stop">やめる</button>`;
  bar.onclick = (e) => {
    const act = e.target.closest('button')?.dataset.share;
    // ファイルを選ぶ画面の代わりに、アプリが受け取った写真をそのまま渡す
    if (act === 'add') els.upload.click();
    else if (act === 'stop') { nativeApp.dropShared(); updateShareBar(); }
  };
  document.body.append(bar);
}

// ---- アプリからの知らせ ----

window.onNativeApp = (event, data) => {
  if (event === 'shared') {
    if (typeof updateShareBar === 'function' && typeof state !== 'undefined') updateShareBar();
  } else if (event === 'saving') {
    toast(`スマホに保存しています… ${data.at} / ${data.of}件（${data.percent}%）`, { duration: 0 });
  } else if (event === 'saved') {
    if (!data.failed) toast(`${data.saved}件をスマホに保存しました（写真アプリの「ホームアルバム」）`, { duration: 5000 });
    else toast(`${data.saved}件を保存しました。${data.failed}件は保存できませんでした`, { error: true, duration: 7000 });
  } else if (event === 'toast') {
    toast(data.text, { error: !!data.error, duration: 5000 });
  }
};

// スマホの「戻る」。'done' = ここで済んだ、'back' = 1 つ前の画面へ、'exit' = アプリを閉じる
window.onNativeBack = () => {
  const dialogs = document.querySelectorAll('dialog[open]');
  if (dialogs.length) {
    dialogs[dialogs.length - 1].close();
    return 'done';
  }
  const shown = (id) => { const el = document.getElementById(id); return !!el && !el.hidden; };
  const busy = document.querySelector('.menu-pop') || shown('editor') || shown('viewer')
    || (typeof gal !== 'undefined' && gal.open) || (typeof state !== 'undefined' && state.selecting);
  if (busy) {
    // 開いているものを閉じる順番は、キーボードの Esc と同じ
    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    return 'done';
  }
  if (typeof parseHash !== 'function') return 'back'; // 管理画面・印刷画面
  if (!parseHash()) return 'exit';
  els.back.click(); // フォルダの中では、ひとつ上のフォルダへ
  return 'done';
};

if (nativeApp) {
  document.documentElement.classList.add('in-app');
  window.print = () => {
    // 用紙の大きさは、画面が @page に書いたものをそのまま使う
    const size = [...document.querySelectorAll('style')]
      .map((s) => s.textContent.match(/@page\s*\{\s*size:\s*([\d.]+)mm\s+([\d.]+)mm/)).filter(Boolean).pop();
    nativeApp.print(document.title, size ? Number(size[1]) : 0, size ? Number(size[2]) : 0);
  };
}

// トップ画面の、アプリだけのメニュー
function showAppMenu(anchor) {
  showMenu(anchor, [
    { label: '読み込み直す', icon: 'rotateR', onClick: () => nativeApp.reload() },
    { label: 'つなぐ PC を変える', icon: 'drive', onClick: () => nativeApp.change() },
  ]);
}
