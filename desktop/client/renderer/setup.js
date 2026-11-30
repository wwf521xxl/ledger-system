const input = document.getElementById('serverUrl');
const testBtn = document.getElementById('testBtn');
const openBtn = document.getElementById('openBtn');
const status = document.getElementById('status');

function setStatus(kind, text) {
  status.className = kind;
  status.textContent = text;
}

async function loadConfig() {
  try {
    const cfg = await window.ledger.getConfig();
    if (cfg && cfg.serverUrl) input.value = cfg.serverUrl;
  } catch (_) {}
}

function normalized() {
  let v = input.value.trim();
  if (!v) return '';
  if (!/^https?:\/\//i.test(v)) v = 'http://' + v;
  return v.replace(/\/+$/, '');
}

async function test() {
  const url = normalized();
  if (!url) {
    setStatus('err', '请先填写服务器地址');
    return false;
  }
  input.value = url;
  setStatus('wait', '正在连接服务器…');
  testBtn.disabled = true;
  openBtn.disabled = true;
  try {
    const result = await window.ledger.testServer(url);
    if (result.ok) {
      setStatus('ok', `连接成功：${url}（HTTP ${result.status}）`);
      return true;
    }
    setStatus('err', `${result.message}\n请确认：主机已开机、地址正确、和主机在同一网络、8080 已放行。`);
    return false;
  } catch (e) {
    setStatus('err', '连接失败：' + e.message);
    return false;
  } finally {
    testBtn.disabled = false;
    openBtn.disabled = false;
  }
}

async function openSystem() {
  const url = normalized();
  if (!url) {
    setStatus('err', '请先填写服务器地址');
    return;
  }
  input.value = url;
  setStatus('wait', '正在进入系统…');
  openBtn.disabled = true;
  try {
    const result = await window.ledger.openSystem(url);
    if (!result.ok) {
      setStatus('err', result.message || '无法打开系统');
      openBtn.disabled = false;
    }
  } catch (e) {
    setStatus('err', '无法打开系统：' + e.message);
    openBtn.disabled = false;
  }
}

testBtn.addEventListener('click', test);
openBtn.addEventListener('click', async () => {
  // 先测试一次，避免进入后白屏
  const ok = await test();
  if (ok) await openSystem();
});
input.addEventListener('keydown', e => {
  if (e.key === 'Enter') openBtn.click();
});

if (window.ledger && window.ledger.onAbout) {
  window.ledger.onAbout(() => alert('统计店铺账务助手\n桌面客户端 v0.1.0'));
}

loadConfig();
