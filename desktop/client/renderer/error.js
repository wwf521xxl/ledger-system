const params = new URLSearchParams(location.search);
const url = params.get('url') || '';
document.getElementById('url').textContent = url || '未设置服务器地址';
document.getElementById('retry').onclick = async () => {
  if (!url) return;
  await window.ledger.openSystem(url);
};
document.getElementById('settings').onclick = () => window.ledger.openSettings();
