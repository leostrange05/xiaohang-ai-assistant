'use strict';
const $ = id => document.getElementById(id);
const fragment = new URLSearchParams(location.hash.slice(1));
if (fragment.has('token')) {
  sessionStorage.setItem('xh-console-session', fragment.get('token'));
  history.replaceState(null, '', location.pathname);
}
const token = sessionStorage.getItem('xh-console-session') || '';
let state = null, config = null, busy = false, page = 'overview', handledJob = '', closed = false;
let pairing = null, qrImageUrl = '', networkLoaded = false;
const titles = {overview:'服务概览',models:'模型配置',devices:'手机管理',records:'调用记录'};
const roles = {analyst:'需求分析',generator:'代码生成',reviewer:'代码审查',reviser:'代码修改',debugger:'调试反馈',execute:'代码运行'};
const profiles = {cloud:'普通 DeepSeek',hybrid:'DeepSeek + 微调模型审查',managed:'基础模式',legacy:'兼容接口',sandbox:'隔离运行'};
const boolFields = ['json_mode','review_json_mode','trust_env','runner_enabled'];
const numFields = ['request_timeout_seconds','max_output_tokens','max_requests','max_concurrent_requests'];
const strFields = ['api_base_url','model_name','review_api_base_url','review_model_name','thinking_mode'];

function notice(text, error=false) {
  $('notice').textContent = text; $('notice').classList.toggle('error', error); $('notice').hidden = !text;
}
async function api(path, method='GET', body) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), path === 'pairing' ? 55000 : ['exit','cancel'].includes(path) ? 45000 : 35000);
  try {
    const response = await fetch('/api/' + path, {method, cache:'no-store', signal:controller.signal,
      headers:{'X-Console-Token':token, ...(method === 'GET' ? {} : {'Content-Type':'application/json'})},
      body:method === 'GET' ? undefined : JSON.stringify(body || {})});
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || '操作失败，请检查控制台状态。');
    return data;
  } catch (e) {
    if (e.name === 'AbortError') throw new Error('请求超时，请检查本机服务状态。');
    throw e;
  } finally { clearTimeout(timeout); }
}
function choosePage(name) {
  if (name === 'models' && $('recording').checked) { notice('录屏模式已隐藏配置页，关闭录屏模式后可编辑。'); return; }
  page = name; $('page-title').textContent = titles[name];
  document.querySelectorAll('[data-view]').forEach(el => el.hidden = el.dataset.view !== name);
  document.querySelectorAll('[data-page]').forEach(el => el.classList.toggle('active', el.dataset.page === name));
  window.scrollTo({top:0,behavior:'instant'});
  if (name === 'devices' && !networkLoaded) perform(loadNetworks);
}
function hybridReady() { return !!(config?.model_name && config?.api_key_set && config?.review_model_name && config?.review_api_base_url); }
function controls() {
  const working = closed || busy || state?.job?.status === 'running';
  document.querySelectorAll('button:not(.nav):not(#hide-result):not(#close-log), #config-form input, #config-form select').forEach(el => el.disabled = working);
  document.querySelectorAll('[data-service="start"]').forEach(el => el.disabled = working || !!state?.running);
  document.querySelectorAll('[data-service="stop"], [data-service="restart"]').forEach(el => el.disabled = working || !state?.running);
  document.querySelectorAll('[data-test], #run-workflow, #execute').forEach(el => el.disabled = working || !state?.ready || !!state?.needs_restart);
  $('copy-token').disabled = working || $('recording').checked || !config?.service_token_set;
  const connected = !!$('device-select').value;
  document.querySelectorAll('[data-device]').forEach(el => el.disabled = working || !connected || (el.dataset.device === 'install' && !state?.apk_available));
  $('download-apk').disabled = working || !state?.apk_available;
  $('cancel-job').disabled = busy || state?.job?.status !== 'running';
  $('startup-log').disabled = working || $('recording').checked;
  document.querySelectorAll('#grants input, #grants select, #pair-host, #pair-profile, #pair-quota').forEach(el => el.disabled = working);
  $('generate-pair').disabled = working || $('recording').checked || !$('pair-host').value;
  $('copy-pair').disabled = working || $('recording').checked || !pairing;
  document.querySelectorAll('#pair-profile [value="hybrid"], #grants [value="hybrid"]').forEach(el => el.disabled = !hybridReady());
  document.querySelector('[data-test="review"]').disabled ||= !config?.review_model_name || !config?.review_api_base_url;
  $('flow-profile').querySelector('[value="hybrid"]').disabled = !config?.review_model_name || !config?.review_api_base_url;
  document.querySelector('[data-local-review="start"]').disabled = working || !!state?.local_reviewer?.ready;
  document.querySelector('[data-local-review="stop"]').disabled = working || !state?.local_reviewer?.running || !!state?.api?.in_flight;
}
async function loadNetworks() {
  const result = await api('pairing/options');
  const selected = $('pair-host').value;
  $('pair-host').replaceChildren();
  if (!result.addresses.length) {
    const option = document.createElement('option'); option.value = ''; option.textContent = '未发现局域网地址，请先让电脑连接热点'; $('pair-host').append(option);
  }
  result.addresses.forEach(a => {
    const option = document.createElement('option'); option.value = a.host; option.textContent = a.label; $('pair-host').append(option);
  });
  if (result.addresses.some(a => a.host === selected)) $('pair-host').value = selected;
  networkLoaded = true;
}
function clearPairDisplay() {
  pairing = null; $('pair-dialog').close(); $('pair-image').removeAttribute('src');
  if (qrImageUrl) URL.revokeObjectURL(qrImageUrl);
  qrImageUrl = '';
}
async function cancelPair() {
  clearPairDisplay();
  await api('pairing', 'DELETE');
}
function renderGrants(devices) {
  $('grant-count').textContent = `${devices.length} 台 · ${devices.filter(d => d.enabled).length} 台已启用`;
  const body = $('grants');
  if (!devices.length) {
    body.replaceChildren(); const cell = body.insertRow().insertCell(); cell.colSpan = 4; cell.className = 'empty';
    cell.textContent = '尚未绑定手机。生成配对码后，用 App 扫码即可。'; return;
  }
  for (const row of [...body.rows]) if (!devices.some(d => d.id === row.dataset.id)) row.remove();
  devices.forEach(device => {
    let row = [...body.rows].find(r => r.dataset.id === device.id);
    if (!row) {
      row = body.insertRow(); row.dataset.id = device.id;
      // Static markup only. Device names and server values are assigned as text/value.
      row.innerHTML = '<td><input class="grant-name" maxlength="60" aria-label="手机名称"><small class="grant-last"></small><small class="grant-state"></small></td><td><select class="grant-profile" aria-label="分配模型方案"><option value="cloud">普通 DeepSeek</option><option value="hybrid">DeepSeek + 微调模型审查</option></select><small class="grant-dirty"></small></td><td><input class="grant-quota" type="number" min="1" max="100000" aria-label="调用额度"><small class="grant-used"></small></td><td><div class="grant-actions"><button class="grant-save">保存</button><button class="grant-reset">重置已用</button><button class="grant-toggle"></button><button class="grant-revoke">解除绑定</button></div></td>';
      row.querySelectorAll('input,select').forEach(el => el.addEventListener('input', () => {
        row.dataset.dirty = 'true'; row.querySelector('.grant-dirty').textContent = '修改后点保存';
      }));
      row.querySelector('.grant-save').onclick = () => perform(async () => {
        const result = await api('grants/' + row.dataset.id, 'PATCH', {
          name:row.querySelector('.grant-name').value.trim(), profile:row.querySelector('.grant-profile').value,
          quota:Number(row.querySelector('.grant-quota').value)});
        delete row.dataset.dirty; return result;
      });
      row.querySelector('.grant-reset').onclick = () => perform(() => api('grants/' + row.dataset.id, 'PATCH', {reset_usage:true}));
      row.querySelector('.grant-toggle').onclick = () => perform(() => api('grants/' + row.dataset.id, 'PATCH', {enabled:row.dataset.enabled !== 'true'}));
      row.querySelector('.grant-revoke').onclick = () => {
        if (confirm('解除这台手机的绑定？原凭据将立即失效，需要重新扫码才能恢复。')) perform(() => api('grants/' + row.dataset.id, 'DELETE'));
      };
    }
    // Polling updates activity without replacing inputs or overwriting unsaved changes.
    if (!row.dataset.dirty) {
      row.querySelector('.grant-name').value = device.name;
      row.querySelector('.grant-profile').value = device.profile;
      row.querySelector('.grant-quota').value = device.quota;
      row.querySelector('.grant-dirty').textContent = device.profile === 'hybrid' && !hybridReady() ? '微调模型尚未配置完成，当前方案暂不可用' : '';
    }
    row.dataset.enabled = String(!!device.enabled);
    row.querySelector('.grant-last').textContent = '最近访问：' + new Date(device.last_seen * 1000).toLocaleString('zh-CN', {hour12:false});
    row.querySelector('.grant-state').textContent = device.enabled ? '已启用' : '已停用';
    row.querySelector('.grant-used').textContent = `已用 ${device.used} 次 · 剩余 ${Math.max(0, device.quota-device.used)}`;
    row.querySelector('.grant-toggle').textContent = device.enabled ? '停用' : '恢复';
  });
}
function fillConfig(data) {
  config = data;
  strFields.forEach(k => $(k).value = data[k] || '');
  numFields.forEach(k => $(k).value = data[k]);
  boolFields.forEach(k => $(k).checked = !!data[k]);
  ['api_key','review_api_key'].forEach(k => $(k).value = '');
  ['clear_api_key','clear_review_api_key','renew_service_token'].forEach(k => $(k).checked = false);
  $('api-key-status').textContent = data.api_key_set ? '已保存 · 不回显' : '尚未配置';
  $('review-key-status').textContent = data.review_api_key_set ? '已保存 · 不回显' : '可选';
  $('config-dirty').textContent = '配置已加载，密钥留空表示保留';
  controls();
}
function renderDevices(devices) {
  const select = $('device-select');
  const selected = select.value;
  const stamp = JSON.stringify(devices) + $('recording').checked;
  if (select.dataset.stamp === stamp) return;
  select.dataset.stamp = stamp;
  select.replaceChildren();
  const first = document.createElement('option'); first.value = ''; first.textContent = devices.length ? '请选择设备' : '未发现设备'; select.append(first);
  devices.forEach(d => {
    const option = document.createElement('option'); option.value = d.serial;
    const label = {device:'已授权',unauthorized:'请在手机上允许 USB 调试',offline:'离线'}[d.state] || d.state;
    option.textContent = `${d.model.replaceAll('_',' ')} · ${label}` + ($('recording').checked ? '' : ` · ${d.serial}`);
    option.disabled = d.state !== 'device'; select.append(option);
  });
  if (devices.some(d => d.serial === selected && d.state === 'device')) select.value = selected;
  else if (devices.filter(d => d.state === 'device').length === 1) select.value = devices.find(d => d.state === 'device').serial;
}
function renderEvents(events) {
  const tbody = $('events'); tbody.replaceChildren();
  if (!events.length) {
    const row = tbody.insertRow(); const cell = row.insertCell(); cell.colSpan = 5; cell.className = 'empty';
    cell.textContent = '还没有调用。手机或控制台发起任务后会显示在这里。'; return;
  }
  events.forEach(e => {
    const row = tbody.insertRow();
    row.insertCell().textContent = new Date(e.at).toLocaleTimeString('zh-CN', {hour12:false});
    const stage = row.insertCell(); stage.textContent = roles[e.role] || e.role;
    const device = document.createElement('small'); device.textContent = e.device_name || '电脑控制台 / 维护接口'; stage.append(device);
    const model = row.insertCell(); model.textContent = e.model || '—';
    const profile = document.createElement('small'); profile.textContent = profiles[e.profile] || e.profile; model.append(profile);
    row.insertCell().textContent = e.status === 'running' ? '处理中' : (e.elapsed_ms / 1000).toFixed(2) + ' s';
    const result = row.insertCell(); result.className = e.status;
    result.textContent = {running:'进行中',success:'成功',failed:'失败'}[e.status] || e.status;
    if (e.error_code) { const error = document.createElement('small'); error.textContent = e.error_code; result.append(error); }
  });
}
function formatStage(obj) {
  const names = {goal:'目标',inputs_outputs:'输入输出',constraints:'约束',open_questions:'待确认',code:'代码',explanation:'说明',key_points:'要点',assumptions:'假设',issues:'审查意见',changes:'修改内容',evidence:'依据',possible_causes:'可能原因',suggestions:'建议',verification_steps:'验证步骤',needs_more_info:'需要补充信息'};
  return Object.entries(obj).filter(([key]) => names[key]).map(([key,val]) => `${names[key]}\n${typeof val === 'string' ? val : JSON.stringify(val,null,2)}`).join('\n\n');
}
function showResult(result) {
  if (!result || $('recording').checked) return;
  if (result.execution) {
    const e = result.execution;
    $('execution-output').textContent = `状态：${e.status}　退出码：${e.exit_code ?? '—'}\n\n标准输出\n${e.stdout}\n\n标准错误\n${e.stderr}`;
    $('execution-output').hidden = false; return;
  }
  let text = '';
  if (result.stages) text = result.stages.map(s => `${roles[s.role]} · ${s.model}\n${formatStage(s.result)}`).join('\n\n────────────────────────\n\n');
  else if (result.content) { try { text = formatStage(JSON.parse(result.content)); } catch { text = result.content; } }
  if (text) { $('result').textContent = text; $('result-panel').hidden = false; }
}
function render(data) {
  if (closed) return;
  state = data;
  $('local-review-controls').hidden = !data.local_reviewer?.installed;
  $('local-review-state').textContent = data.local_reviewer?.ready ? '本机微调模型 运行中' : data.local_reviewer?.running ? '本机微调模型 启动中 / 异常' : '本机微调模型 未启动';
  $('api-state').textContent = data.ready ? 'API 服务运行中' : data.running ? '服务启动中 / 暂无响应' : 'API 服务已停止';
  $('api-address').textContent = data.url;
  $('restart-hint').hidden = !data.needs_restart;
  const caps = data.api?.capabilities;
  for (const target of ['cloud','review']) {
    const configured = target === 'cloud' ? !!(config?.model_name && config?.api_key_set) : !!(config?.review_model_name && config?.review_api_base_url);
    const check = data.checks[target];
    $(target + '-status').textContent = check ? (check.ok ? '上次测试通过' : '上次测试失败') : configured ? '已配置 · 待测试' : target === 'cloud' ? '未配置' : '待部署';
    $(target + '-model').textContent = (target === 'cloud' ? caps?.cloud_model || config?.model_name : caps?.review_model || config?.review_model_name) || '尚未配置';
  }
  $('quota').textContent = data.api ? `${data.api.attempts} / ${data.api.max_requests}` : '—';
  $('in-flight').textContent = data.api ? `当前进行中：${data.api.in_flight} · 重启后额度重置` : '服务尚未启动';
  $('docker-state').textContent = !data.docker.checked ? '尚未检查' : !data.docker.engine ? '引擎未就绪' : !data.docker.image ? '需要准备镜像' : '引擎与镜像已就绪';
  renderDevices(data.devices); renderEvents(data.events);
  renderGrants(data.paired_devices || []);
  if (pairing && !data.pairing_active) {
    const expired = Date.now() / 1000 >= pairing.expires_at;
    clearPairDisplay(); notice(expired ? '配对码已过期，可以重新生成。' : '配对码已使用或作废。设备授权已刷新。');
  }
  const job = data.job;
  $('job').hidden = !job || job.status !== 'running';
  if (job?.status === 'running') $('job-text').textContent = job.label + ' · ' + job.message;
  if (job && job.status !== 'running' && job.id !== handledJob) {
    handledJob = job.id; notice(job.message, job.status === 'failed');
    if (job.status === 'success') showResult(job.result);
  }
  controls();
}
async function refresh() {
  if (closed) return;
  try { render(await api('state')); }
  catch (e) { if (!closed) { $('api-state').textContent = '控制台连接中断'; notice(e.message, true); } }
}
async function perform(action) {
  if (busy || state?.job?.status === 'running') return;
  busy = true; controls(); notice('');
  try {
    const result = await action();
    if (result?.job_id) { $('result-panel').hidden = true; $('execution-output').hidden = true; }
    if (result?.message) notice(result.message);
    if (!closed) await refresh();
  } catch (e) { notice(e.message || '操作失败。', true); }
  finally { busy = false; controls(); }
}
async function copy(text) {
  await navigator.clipboard.writeText(text); notice('已复制。');
}
document.querySelectorAll('[data-page]').forEach(el => el.addEventListener('click', () => choosePage(el.dataset.page)));
document.querySelectorAll('[data-service]').forEach(el => el.addEventListener('click', () => perform(() => api('service/' + el.dataset.service, 'POST'))));
document.querySelectorAll('[data-test]').forEach(el => el.addEventListener('click', () => perform(() => api('test/' + el.dataset.test, 'POST'))));
document.querySelectorAll('[data-local-review]').forEach(el => el.addEventListener('click', () => perform(() => api('local-review/' + el.dataset.localReview, 'POST'))));
document.querySelectorAll('[data-docker]').forEach(el => el.addEventListener('click', () => perform(() => api('docker/' + el.dataset.docker, 'POST'))));
document.querySelectorAll('[data-device]').forEach(el => el.addEventListener('click', () => perform(() => api('devices/' + el.dataset.device, 'POST', {serial:$('device-select').value}))));
$('device-select').addEventListener('change', controls);
$('refresh-devices').addEventListener('click', () => perform(() => api('devices/refresh', 'POST')));
document.querySelectorAll('[data-models]').forEach(el => el.addEventListener('click', () => perform(async () => {
  const target = el.dataset.models;
  const result = await api('models/' + target, 'POST', {base:$(target === 'cloud' ? 'api_base_url' : 'review_api_base_url').value.trim(), key:$(target === 'cloud' ? 'api_key' : 'review_api_key').value.trim()});
  const list = $(target + '-model-list'); list.replaceChildren();
  result.models.forEach(id => { const option = document.createElement('option'); option.value = id; list.append(option); });
  return result;
})));
['api_base_url','api_key','review_api_base_url','review_api_key'].forEach(id => $(id).addEventListener('input', () => $(id.startsWith('review') ? 'review-model-list' : 'cloud-model-list').replaceChildren()));
$('config-form').addEventListener('input', () => $('config-dirty').textContent = '有未保存的修改');
$('config-form').addEventListener('submit', e => { e.preventDefault(); perform(async () => {
  const values = {};
  strFields.forEach(k => values[k] = $(k).value.trim());
  numFields.forEach(k => values[k] = Number($(k).value));
  boolFields.forEach(k => values[k] = $(k).checked);
  ['api_key','review_api_key'].forEach(k => values[k] = $(k).value.trim());
  ['clear_api_key','clear_review_api_key','renew_service_token'].forEach(k => values[k] = $(k).checked);
  const result = await api('config', 'POST', values); fillConfig(result.config); return result;
}); });
$('copy-token').addEventListener('click', () => perform(async () => { const data = await api('service-token','POST'); await copy(data.token); }));
$('refresh-network').addEventListener('click', () => perform(loadNetworks));
$('pair-host').addEventListener('change', controls);
$('allow-hotspot').addEventListener('click', () => perform(() => api('firewall','POST')));
$('generate-pair').addEventListener('click', () => perform(async () => {
  const result = await api('pairing','POST',{host:$('pair-host').value, profile:$('pair-profile').value, quota:Number($('pair-quota').value)});
  config = await api('config'); // Pairing may rotate the old shared maintenance token.
  if ($('recording').checked) { await cancelPair(); return; }
  clearPairDisplay(); pairing = result;
  qrImageUrl = URL.createObjectURL(new Blob([result.svg], {type:'image/svg+xml'}));
  $('pair-image').src = qrImageUrl; $('pair-address').textContent = result.url;
  $('pair-dialog').showModal(); updateCountdown();
}));
$('close-pair').addEventListener('click', () => perform(cancelPair));
$('pair-dialog').addEventListener('cancel', e => { e.preventDefault(); perform(cancelPair); });
$('copy-pair').addEventListener('click', () => perform(() => copy(pairing.payload)));
function updateCountdown() {
  if (!pairing) return;
  const left = Math.max(0, Math.ceil(pairing.expires_at - Date.now()/1000));
  $('pair-expiry').textContent = `剩余 ${Math.floor(left/60)} 分 ${left%60} 秒 · 仅可使用一次`;
  if (!left) { clearPairDisplay(); notice('配对码已过期，请重新生成。'); }
}
setInterval(updateCountdown, 1000);
$('download-apk').addEventListener('click', () => perform(async () => {
  const response = await fetch('/api/apk', {headers:{'X-Console-Token':token}});
  if (!response.ok) throw new Error('APK 下载失败，请确认已构建。');
  const url = URL.createObjectURL(await response.blob()); const link = document.createElement('a');
  link.href = url; link.download = 'xiaohang-debug.apk'; link.click(); setTimeout(() => URL.revokeObjectURL(url), 10000);
}));
$('run-workflow').addEventListener('click', () => perform(() => api('workflow','POST',{profile:$('flow-profile').value,language:$('flow-language').value,requirement:$('flow-requirement').value})));
$('execute').addEventListener('click', () => perform(() => api('execute','POST',{language:$('execute-language').value,code:$('execute-code').value,stdin:$('execute-stdin').value})));
$('execute-language').addEventListener('change', () => $('execute-code').value = $('execute-language').value === 'C' ? '#include <stdio.h>\nint main(void) {\n    puts("Hello, Xiaohang!");\n    return 0;\n}' : 'print("Hello, Xiaohang!")');
$('clear-events').addEventListener('click', () => perform(() => api('events','DELETE')));
$('cancel-job').addEventListener('click', async () => {
  busy = true; controls();
  try { const result = await api('cancel','POST'); await refresh(); notice(result.message); }
  catch (e) { notice(e.message, true); }
  finally { busy = false; controls(); }
});
$('startup-log').addEventListener('click', () => perform(async () => { $('log-text').textContent = (await api('log')).text; $('log-dialog').showModal(); }));
$('close-log').addEventListener('click', () => $('log-dialog').close());
$('hide-result').addEventListener('click', () => $('result-panel').hidden = true);
$('recording').addEventListener('change', () => {
  document.body.classList.toggle('recording-on', $('recording').checked);
  if ($('recording').checked) {
    if (pairing) cancelPair().catch(e => notice(e.message, true));
    if (page === 'models') choosePage('overview');
    $('result-panel').hidden = true; $('execution-output').hidden = true;
    $('log-dialog').close(); notice('录屏模式：隐藏配置、配对码、令牌复制和详细输出，手机授权和调用记录照常显示。');
  } else notice('');
  if (state) render(state);
});
$('exit').addEventListener('click', () => {
  if (!confirm('退出控制台，同时停止由它启动的 API 和本机微调模型服务？')) return;
  perform(async () => { const result = await api('exit','POST'); closed = true; $('api-state').textContent = '控制台已关闭'; sessionStorage.removeItem('xh-console-session'); return result; });
});
(async () => {
  try { fillConfig(await api('config')); await refresh(); }
  catch (e) { notice(e.message, true); }
  async function poll() { if (closed) return; await refresh(); setTimeout(poll, 2000); }
  setTimeout(poll, 2000);
})();
