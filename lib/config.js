// 設定ファイル (data/config.json) の読み書き
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

// HOME_ALBUM_DATA は試験用。本物の設定や写真に触れずに、別の場所の設定で動かせる
const DATA_DIR = process.env.HOME_ALBUM_DATA ? path.resolve(process.env.HOME_ALBUM_DATA) : path.join(__dirname, '..', 'data');
const CONFIG_FILE = path.join(DATA_DIR, 'config.json');

const DEFAULTS = {
  port: 8080,
  albums: [],   // { id, name, path, allowEdit }
  // アルバムの並び順: name-desc (名前の降順・自動) / name-asc (名前の昇順・自動) / manual (管理画面で手動)
  albumOrder: 'name-desc',
  admin: null,  // { salt, hash }
};

let current = null;

function load() {
  fs.mkdirSync(DATA_DIR, { recursive: true });
  try {
    const raw = JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8'));
    current = { ...DEFAULTS, ...raw };
  } catch (e) {
    if (e.code !== 'ENOENT') console.warn('設定ファイルを読み込めませんでした。初期設定で起動します:', e.message);
    current = structuredClone(DEFAULTS);
  }
  if (!Array.isArray(current.albums)) current.albums = [];
  if (!ALBUM_ORDERS.includes(current.albumOrder)) current.albumOrder = DEFAULTS.albumOrder;
  sortAlbums();
  return current;
}

const ALBUM_ORDERS = ['name-desc', 'name-asc', 'manual'];
const collator = new Intl.Collator('ja', { numeric: true, sensitivity: 'base' });

// 並び順が自動 (名前順) のときは、アルバムを名前で並べ直す。手動のときは何もしない
function sortAlbums() {
  const cfg = current;
  if (!cfg || cfg.albumOrder === 'manual') return;
  const dir = cfg.albumOrder === 'name-asc' ? 1 : -1;
  cfg.albums.sort((a, b) => dir * collator.compare(a.name, b.name));
}

function get() {
  return current || load();
}

function save() {
  const tmp = CONFIG_FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(current, null, 2), 'utf8');
  fs.renameSync(tmp, CONFIG_FILE);
}

function findAlbum(id) {
  return get().albums.find((a) => a.id === id) || null;
}

function newId() {
  return crypto.randomBytes(6).toString('hex');
}

function hashPassword(password, salt = crypto.randomBytes(16).toString('hex')) {
  const hash = crypto.scryptSync(String(password), salt, 64).toString('hex');
  return { salt, hash };
}

function verifyPassword(password) {
  const admin = get().admin;
  if (!admin) return false;
  const { hash } = hashPassword(password, admin.salt);
  return crypto.timingSafeEqual(Buffer.from(hash, 'hex'), Buffer.from(admin.hash, 'hex'));
}

function setPassword(password) {
  get().admin = hashPassword(password);
  save();
}

module.exports = { DATA_DIR, ALBUM_ORDERS, load, get, save, sortAlbums, findAlbum, newId, verifyPassword, setPassword };
