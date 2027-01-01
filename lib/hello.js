// スマホアプリ (android/) への名乗り。
// アプリは、つなぐたびにでたらめな言葉 (ask) を送り、このPCの鍵で付けた印を確かめる。
// よその Wi-Fi に同じアドレスの別の機器があっても、印を作れないので、アプリはそちらへつながない。
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { DATA_DIR } = require('./config');
const { lanAddresses } = require('./network');

const KEY_FILE = path.join(DATA_DIR, 'app-key.pem'); // 人に渡さない。なくすと、アプリが「別の PC」とたずね直す
let key = null;

function loadKey() {
  if (key) return key;
  let pem;
  try {
    pem = fs.readFileSync(KEY_FILE, 'utf8');
  } catch (e) {
    if (e.code !== 'ENOENT') throw e;
    pem = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' }).privateKey.export({ type: 'pkcs8', format: 'pem' });
    fs.mkdirSync(DATA_DIR, { recursive: true });
    fs.writeFileSync(KEY_FILE, pem, { mode: 0o600 });
  }
  const secret = crypto.createPrivateKey(pem);
  key = { secret, open: crypto.createPublicKey(secret).export({ type: 'spki', format: 'der' }).toString('base64') };
  return key;
}

function hello(ask, port) {
  const { secret, open } = loadKey();
  return {
    app: 'home-album',
    name: os.hostname(),
    at: lanAddresses().slice(0, 4).map((ip) => `${ip}:${port}`).join(','),
    key: open,
    proof: crypto.sign('sha256', Buffer.from(`home-album hello\n${ask}`), secret).toString('base64'),
  };
}

module.exports = { hello };
