const TENANTS = {
  't-10001': {
    label: 'Acme AI',
    plan: 'pro',
    key: 'ak_live_demo_10001_primary',
    agents: ['support-bot', 'research-bot', 'sales-bot', 'ops-bot', 'error-bot', 'rag-fallback'],
    models: ['gpt-4o-mini', 'gpt-4o', 'claude-3-5-sonnet'],
    note: 'pro 档 · 50 QPS · 100k req/day',
  },
  't-10002': {
    label: 'Beta Labs',
    plan: 'free',
    key: 'ak_live_demo_10002_primary',
    agents: ['support-bot'],
    models: ['gpt-4o-mini'],
    note: 'free 档 · 5 QPS · 1k req/day',
  },
};

const state = {
  tenantId: 't-10001',
  mode: 'run',
};

const $ = (selector, root = document) => root.querySelector(selector);
const $$ = (selector, root = document) => [...root.querySelectorAll(selector)];
const el = (tag, className = '', text = '') => {
  const node = document.createElement(tag);
  if (className) node.className = className;
  node.textContent = text;
  return node;
};
const formatNumber = (value) => Number(value || 0).toLocaleString('en-US');
const compactNumber = (value) => new Intl.NumberFormat('en-US', {
  notation: 'compact',
  maximumFractionDigits: 1,
}).format(Number(value || 0));
const elapsed = (started) => `${Math.max(0, Math.round(performance.now() - started))} ms`;
const clockTime = (value) => {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value || '';
  return date.toLocaleTimeString('zh-CN', { hour12: false });
};

const dom = {
  tenantSelect: $('#tenant-select'),
  tenantNote: $('#tenant-note'),
  agentSelect: $('#agent-select'),
  modelSelect: $('#model-select'),
  maxTokens: $('#max-tokens'),
  accessKey: $('#access-key'),
  faultSelect: $('#fault-select'),
  agentInput: $('#agent-input'),
  agentForm: $('#agent-form'),
  agentSend: $('#agent-send'),
  agentSendLabel: $('#agent-send-label'),
  agentClear: $('#agent-clear'),
  agentMeta: $('#agent-meta'),
  agentBody: $('#agent-response-body'),
  agentRawBox: $('#agent-raw-box'),
  agentRawSummary: $('#agent-raw-summary'),
  agentRaw: $('#agent-raw'),
  toolForm: $('#tool-form'),
  toolAgent: $('#tool-agent'),
  toolName: $('#tool-name'),
  toolArguments: $('#tool-arguments'),
  toolSend: $('#tool-send'),
  toolSendLabel: $('#tool-send-label'),
  toolResult: $('#tool-result'),
  quotaTenant: $('#quota-tenant'),
  quotaRefresh: $('#quota-refresh'),
  quotaError: $('#quota-error'),
  usageList: $('#usage-list'),
  auditList: $('#audit-list'),
  usageRefresh: $('#usage-refresh'),
  runtimeEnvironment: $('#runtime-environment'),
  runtimeProfile: $('#runtime-profile'),
  runtimeDetail: $('#runtime-detail'),
  runtimeNote: $('#runtime-note'),
  runtimeFooter: $('#runtime-footer'),
};

function authHeaders(extra = {}) {
  return {
    'X-Tenant-Id': state.tenantId,
    'X-Access-Key': dom.accessKey.value.trim(),
    ...extra,
  };
}

function fillSelect(select, values, preferred) {
  const previous = preferred ?? select.value;
  select.replaceChildren(...values.map((value) => {
    const option = document.createElement('option');
    option.value = value;
    option.textContent = value;
    return option;
  }));
  select.value = values.includes(previous) ? previous : values[0];
}

function setTenant(tenantId, { initial = false } = {}) {
  const tenant = TENANTS[tenantId];
  if (!tenant) return;
  state.tenantId = tenantId;
  dom.tenantSelect.value = tenantId;
  dom.accessKey.value = tenant.key;
  fillSelect(dom.agentSelect, tenant.agents, initial ? 'support-bot' : dom.agentSelect.value);
  fillSelect(dom.modelSelect, tenant.models, initial ? 'gpt-4o-mini' : dom.modelSelect.value);
  fillSelect(dom.toolAgent, tenant.agents, initial
    ? (tenant.agents.includes('ops-bot') ? 'ops-bot' : 'support-bot')
    : dom.toolAgent.value);
  dom.tenantNote.textContent = `${tenant.label} · ${tenant.note}`;
  dom.quotaTenant.textContent = `${tenantId} · ${tenant.plan}`;
  if (!initial) {
    dom.agentBody.replaceChildren(el('p', 'placeholder', '点击「发送请求」，响应会出现在这里。'));
    setMeta([metaChip('尚未发送')]);
    showRaw('', '', false);
    dom.toolResult.replaceChildren(el('p', 'placeholder', '调用结果会显示在这里；权限或路由问题会以统一错误体返回。'));
  }
  void loadQuota();
  void loadAnalytics();
}

function setMeta(chips) {
  dom.agentMeta.replaceChildren(...chips);
}

function metaChip(text) {
  return el('span', 'stat-chip', text);
}

function showRaw(text, summary = '查看原始响应', open = false) {
  dom.agentRawBox.hidden = !text;
  if (!text) return;
  dom.agentRawSummary.textContent = summary;
  dom.agentRaw.textContent = text;
  dom.agentRawBox.open = open;
}

function errorFrom(data, text, status) {
  if (data && typeof data === 'object' && data.error) return data.error;
  if (data && typeof data === 'object' && (data.message || data.code)) return data;
  return { code: `HTTP_${status || 'ERROR'}`, message: text || '请求失败' };
}

function errorBox(status, error) {
  const box = el('div', 'error-box');
  box.append(el('code', '', `${status ? `${status} · ` : ''}${error.code || 'ERROR'}`));
  box.append(el('div', '', error.message || '请求失败'));
  if (error.trace_id) box.append(el('div', '', `trace: ${error.trace_id}`));
  return box;
}

function setAgentBusy(busy) {
  dom.agentSend.disabled = busy;
  dom.agentSendLabel.textContent = busy
    ? (state.mode === 'stream' ? '流式请求中…' : '请求中…')
    : (state.mode === 'stream' ? '发送流式请求' : '发送请求');
}

function setToolBusy(busy) {
  dom.toolSend.disabled = busy;
  dom.toolSendLabel.textContent = busy ? '调用中…' : '调用工具';
}

function usageOf(data) {
  if (!data || typeof data !== 'object') return null;
  if (data.usage && typeof data.usage === 'object') return data.usage;
  const input = data.input_tokens ?? data.prompt_tokens;
  const output = data.output_tokens ?? data.completion_tokens;
  const total = data.total_tokens;
  if (input !== undefined || output !== undefined || total !== undefined) {
    return { prompt_tokens: input, completion_tokens: output, total_tokens: total };
  }
  return null;
}

function addUsageStats(container, usage) {
  if (!usage) return;
  const input = usage.prompt_tokens ?? usage.input_tokens;
  const output = usage.completion_tokens ?? usage.output_tokens;
  const total = usage.total_tokens ?? ((input || 0) + (output || 0));
  if (total === undefined) return;
  container.append(
    metaChip(`in ${formatNumber(input || 0)}`),
    metaChip(`out ${formatNumber(output || 0)}`),
    metaChip(`total ${formatNumber(total || 0)}`),
  );
}

function responseMeta(response, ms, extra = []) {
  const chips = [
    metaChip(`${response.status} ${response.statusText || ''}`.trim()),
    metaChip(ms),
    ...extra,
  ];
  const route = response.headers.get('x-gateway-route');
  const degraded = response.headers.get('x-gateway-degraded');
  if (route) chips.push(metaChip(`route ${route}`));
  if (degraded) chips.push(metaChip(`degraded ${degraded}`));
  return chips.filter(Boolean);
}

async function request(path, options) {
  const response = await fetch(path, options);
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = null;
  }
  return { response, text, data };
}

function parseSseBlock(block) {
  let event = 'message';
  const dataLines = [];
  for (const line of block.split(/\r?\n/)) {
    if (line.startsWith('event:')) event = line.slice(6).trim();
    else if (line.startsWith('data:')) {
      const value = line.slice(5);
      dataLines.push(value.startsWith(' ') ? value.slice(1) : value);
    }
  }
  const dataText = dataLines.join('\n');
  let payload = null;
  if (dataText && dataText !== '[DONE]') {
    try {
      payload = JSON.parse(dataText);
    } catch {
      payload = null;
    }
  }
  return { event, dataText, payload, raw: block, done: dataText === '[DONE]' };
}

async function readSse(response, onEvent) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let stop = false;
  try {
    while (!stop) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      while (true) {
        const boundary = buffer.match(/\r?\n\r?\n/);
        if (!boundary) break;
        const block = buffer.slice(0, boundary.index);
        buffer = buffer.slice(boundary.index + boundary[0].length);
        if (!block.trim()) continue;
        if (onEvent(parseSseBlock(block)) === false) {
          stop = true;
          break;
        }
      }
    }
    if (!stop && buffer.trim()) onEvent(parseSseBlock(buffer));
  } finally {
    await reader.cancel().catch(() => {});
  }
}

function readAgentFields() {
  const input = dom.agentInput.value.trim();
  if (!input) {
    return { error: { code: 'INVALID_INPUT', message: '请输入 Agent 输入内容' } };
  }
  const maxTokens = Number(dom.maxTokens.value);
  if (!Number.isInteger(maxTokens) || maxTokens <= 0) {
    return { error: { code: 'INVALID_INPUT', message: 'max_tokens 必须是正整数' } };
  }
  return {
    input,
    maxTokens,
    agentId: dom.agentSelect.value,
    model: dom.modelSelect.value,
    fault: dom.faultSelect.value,
  };
}

function agentHeaders(extra = {}) {
  const headers = authHeaders(extra);
  if (dom.faultSelect.value && dom.faultSelect.value !== 'none') {
    headers['X-Mock-Fault'] = dom.faultSelect.value;
  }
  return headers;
}

async function sendAgentRun(fields, started) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 30000);
  try {
    const { response, text, data } = await request('/v1/agent/run', {
      method: 'POST',
      headers: agentHeaders({ 'Content-Type': 'application/json', Accept: 'application/json' }),
      body: JSON.stringify({
        agent_id: fields.agentId,
        input: fields.input,
        model: fields.model,
        max_tokens: fields.maxTokens,
      }),
      signal: controller.signal,
    });
    const ms = elapsed(started);
    if (!response.ok) {
      const error = errorFrom(data, text, response.status);
      dom.agentBody.replaceChildren(errorBox(response.status, error));
      setMeta(responseMeta(response, ms));
      showRaw(text, '查看错误原始响应', true);
      return;
    }
    const answer = data?.answer
      ?? data?.message
      ?? data?.choices?.[0]?.message?.content
      ?? JSON.stringify(data, null, 2);
    const answerNode = el('div', 'answer-text', answer);
    const stats = el('div', 'result-stats');
    addUsageStats(stats, usageOf(data));
    if (data?.degraded) stats.append(metaChip('degraded'));
    if (data?.agent_id) stats.append(metaChip(`agent ${data.agent_id}`));
    dom.agentBody.replaceChildren(answerNode, stats);
    setMeta(responseMeta(response, ms, [
      data?.trace_id ? metaChip(`trace ${data.trace_id.slice(0, 8)}`) : null,
    ].filter(Boolean)));
    showRaw(JSON.stringify(data, null, 2), '查看原始响应');
  } finally {
    clearTimeout(timeout);
  }
}

async function sendAgentStream(fields, started) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 30000);
  const answer = el('div', 'answer-text');
  const stats = el('div', 'result-stats');
  const errorSlot = el('div');
  let rawLog = '';
  let streamError = null;

  dom.agentBody.replaceChildren(answer, stats, errorSlot);
  setMeta([metaChip('SSE 连接中…')]);
  const query = new URLSearchParams({
    agent_id: fields.agentId,
    input: fields.input,
    model: fields.model,
    max_tokens: String(fields.maxTokens),
  });
  try {
    const response = await fetch(`/v1/agent/stream?${query}`, {
      headers: agentHeaders({ Accept: 'text/event-stream' }),
      signal: controller.signal,
    });
    if (!response.ok) {
      const text = await response.text();
      let data = null;
      try { data = text ? JSON.parse(text) : null; } catch { /* keep raw error body */ }
      const error = errorFrom(data, text, response.status);
      dom.agentBody.replaceChildren(errorBox(response.status, error));
      setMeta(responseMeta(response, elapsed(started)));
      showRaw(text, '查看错误原始响应', true);
      return;
    }
    if (!(response.headers.get('content-type') || '').includes('text/event-stream')) {
      const text = await response.text();
      let data = null;
      try { data = text ? JSON.parse(text) : null; } catch { /* keep raw error body */ }
      const error = errorFrom(data, text, response.status);
      dom.agentBody.replaceChildren(errorBox(response.status, error));
      setMeta(responseMeta(response, elapsed(started)));
      showRaw(text, '查看错误原始响应', true);
      return;
    }
    setMeta(responseMeta(response, elapsed(started), [metaChip('SSE')]));

    await readSse(response, (event) => {
      rawLog += `${event.raw}\n\n`;
      if (event.done) return false;
      const payload = event.payload;
      if (!payload) return true;
      if (event.event === 'token' || payload.type === 'delta') {
        const content = payload.content ?? payload.delta?.content ?? '';
        if (content) answer.textContent += content;
      } else if (event.event === 'usage' || payload.type === 'usage') {
        addUsageStats(stats, payload.usage || payload);
      } else if (event.event === 'error' || payload.type === 'error') {
        streamError = payload.error || payload;
        errorSlot.replaceChildren(errorBox(response.status, streamError));
      }
      return true;
    });

    if (!answer.textContent && !streamError) answer.textContent = '（流式响应没有返回正文）';
    setMeta(responseMeta(response, elapsed(started), [metaChip('SSE')]));
    showRaw(rawLog.trim(), '查看原始 SSE', Boolean(streamError));
  } catch (error) {
    const timeoutError = error.name === 'AbortError';
    const view = timeoutError
      ? { code: 'REQUEST_TIMEOUT', message: '流式请求超过 30 秒，界面已取消等待' }
      : { code: 'NETWORK_ERROR', message: error.message };
    dom.agentBody.replaceChildren(errorBox(0, view));
    setMeta([metaChip(timeoutError ? 'TIMEOUT' : 'NETWORK ERROR')]);
    showRaw('', '', false);
  } finally {
    clearTimeout(timeout);
  }
}

async function sendAgent() {
  const fields = readAgentFields();
  if (fields.error) {
    dom.agentBody.replaceChildren(errorBox(0, fields.error));
    setMeta([metaChip('VALIDATION')]);
    showRaw('', '', false);
    return;
  }
  setAgentBusy(true);
  dom.agentRawBox.hidden = true;
  dom.agentBody.replaceChildren(el('p', 'placeholder', '请求中…'));
  setMeta([metaChip('请求中…')]);
  dom.agentBody.scrollIntoView({ behavior: 'smooth', block: 'center' });
  try {
    const started = performance.now();
    if (state.mode === 'stream') await sendAgentStream(fields, started);
    else await sendAgentRun(fields, started);
    void loadQuota();
    setTimeout(() => void loadAnalytics(), 1200);
  } catch (error) {
    const view = error.name === 'AbortError'
      ? { code: 'REQUEST_TIMEOUT', message: '请求超过 30 秒，界面已取消等待' }
      : { code: 'NETWORK_ERROR', message: error.message };
    dom.agentBody.replaceChildren(errorBox(0, view));
    setMeta([metaChip('NETWORK ERROR')]);
    showRaw('', '', false);
  } finally {
    setAgentBusy(false);
  }
}

async function sendTool() {
  let args;
  try {
    args = JSON.parse(dom.toolArguments.value || '{}');
    if (!args || typeof args !== 'object' || Array.isArray(args)) throw new Error('arguments 必须是 JSON 对象');
  } catch (error) {
    dom.toolResult.replaceChildren(errorBox(0, { code: 'INVALID_INPUT', message: error.message }));
    return;
  }
  setToolBusy(true);
  const started = performance.now();
  dom.toolResult.replaceChildren(el('p', 'placeholder', '调用中…'));
  dom.toolResult.scrollIntoView({ behavior: 'smooth', block: 'center' });
  try {
    const { response, text, data } = await request('/v1/tool/call', {
      method: 'POST',
      headers: agentHeaders({ 'Content-Type': 'application/json', Accept: 'application/json' }),
      body: JSON.stringify({
        agent_id: dom.toolAgent.value,
        tool_name: dom.toolName.value,
        arguments: args,
      }),
    });
    const ms = elapsed(started);
    const meta = el('div', 'response-meta');
    meta.append(metaChip(`${response.status} ${response.statusText || ''}`.trim()), metaChip(ms));
    const hitl = response.headers.get('x-gateway-hitl');
    if (hitl) meta.append(metaChip('HITL'));
    if (!response.ok) {
      dom.toolResult.replaceChildren(meta, errorBox(response.status, errorFrom(data, text, response.status)));
    } else {
      const pre = el('pre', 'raw-details-pre', JSON.stringify(data, null, 2));
      pre.className = 'tool-json';
      dom.toolResult.replaceChildren(meta, pre);
    }
    void loadQuota();
    setTimeout(() => void loadAnalytics(), 1200);
  } catch (error) {
    dom.toolResult.replaceChildren(errorBox(0, { code: 'NETWORK_ERROR', message: error.message }));
  } finally {
    setToolBusy(false);
  }
}

function setBar(id, value, limit) {
  const bar = $(id);
  if (!bar) return;
  const percent = limit > 0 ? Math.min(100, Math.max(0, (value / limit) * 100)) : 0;
  bar.style.width = `${percent}%`;
}

function quotaText(limit, used) {
  if (limit <= 0) return `${formatNumber(used)} / 不限`;
  return `${formatNumber(used)} / ${formatNumber(limit)}`;
}

async function loadQuota() {
  try {
    const { response, text, data } = await request('/v1/quota/info', { headers: authHeaders() });
    if (!response.ok) throw new Error(errorFrom(data, text, response.status).message || `HTTP ${response.status}`);
    dom.quotaError.hidden = true;
    dom.quotaTenant.textContent = `${state.tenantId} · ${TENANTS[state.tenantId]?.plan || 'unknown'}`;
    const requestLimit = data.daily_request_limit || 0;
    const tokenLimit = data.daily_token_limit || 0;
    const connLimit = data.max_sse_connections || 0;
    const tokenUsed = (data.daily_token_used || 0) + (data.daily_token_reserved || 0);
    $('#quota-requests').textContent = compactNumber(data.daily_request_used);
    $('#quota-requests-sub').textContent = quotaText(requestLimit, data.daily_request_used);
    setBar('#quota-requests-bar', data.daily_request_used || 0, requestLimit);
    $('#quota-tokens').textContent = compactNumber(tokenUsed);
    $('#quota-tokens-sub').textContent = `${quotaText(tokenLimit, tokenUsed)}${data.daily_token_reserved ? ` · 预占 ${compactNumber(data.daily_token_reserved)}` : ''}`;
    setBar('#quota-tokens-bar', tokenUsed, tokenLimit);
    $('#quota-conns').textContent = `${data.active_sse_connections || 0}`;
    $('#quota-conns-sub').textContent = quotaText(connLimit, data.active_sse_connections || 0);
    setBar('#quota-conns-bar', data.active_sse_connections || 0, connLimit);
    $('#quota-qps').textContent = `QPS ${data.qps_limit > 0 ? data.qps_limit : '不限'}`;
    $('#quota-global').textContent = `Global ${data.global_qps_limit > 0 ? data.global_qps_limit : '不限'}`;
    $('#quota-date').textContent = data.date || '';
  } catch (error) {
    dom.quotaError.hidden = false;
    dom.quotaError.textContent = `配额读取失败：${error.message}`;
  }
}

function emptyList(text) {
  return el('p', 'placeholder compact-placeholder', text);
}

function statusClass(status) {
  if (status >= 500) return 'status-err';
  if (status >= 400) return 'status-warn';
  return 'status-ok';
}

function renderUsageEvents(events) {
  const visible = Array.isArray(events)
    ? events.filter((event) => event.path !== '/v1/quota/info')
    : [];
  if (visible.length === 0) {
    dom.usageList.replaceChildren(emptyList('暂无用量事件。发送请求后，异步链路的记录会出现在这里。'));
    return;
  }
  const rows = visible.slice(0, 8).map((event) => {
    const row = el('div', 'event-row');
    const top = el('div', 'event-top');
    top.append(
      el('span', 'event-route', `${event.method || 'POST'} ${event.path || '/v1/agent/run'}`),
      el('span', `event-status ${statusClass(event.status)}`, String(event.status ?? '—')),
    );
    const bottom = el('div', 'event-bottom');
    if (event.agent_id) bottom.append(el('span', '', event.agent_id));
    bottom.append(
      el('span', '', `${formatNumber(event.total_tokens || 0)} tok`),
      el('span', '', `${event.duration_ms || 0} ms`),
      el('span', '', clockTime(event.occurred_at)),
    );
    if (event.error_code) bottom.append(el('span', '', event.error_code));
    row.append(top, bottom);
    return row;
  });
  dom.usageList.replaceChildren(...rows);
}

function renderAuditEvents(events) {
  if (!Array.isArray(events) || events.length === 0) {
    dom.auditList.replaceChildren(emptyList('暂无审计事件。高风险工具调用后会出现在这里。'));
    return;
  }
  const rows = events.slice(0, 5).map((event) => {
    const row = el('div', 'event-row');
    const top = el('div', 'event-top');
    const severity = (event.severity || 'info').toLowerCase();
    top.append(
      el('span', `severity severity-${severity}`, severity.toUpperCase()),
      el('span', 'event-route', event.action || 'AUDIT'),
    );
    const bottom = el('div', 'event-bottom');
    if (event.resource_id) bottom.append(el('span', '', event.resource_id));
    if (event.actor) bottom.append(el('span', '', event.actor));
    bottom.append(el('span', '', clockTime(event.occurred_at)));
    row.append(top, bottom);
    return row;
  });
  dom.auditList.replaceChildren(...rows);
}

async function loadAnalytics() {
  try {
    const headers = authHeaders();
    const [usageResponse, auditResponse] = await Promise.all([
      request(`/analytics/v1/usage/recent?tenant_id=${encodeURIComponent(state.tenantId)}&limit=20`, { headers }),
      request(`/analytics/v1/audit/recent?tenant_id=${encodeURIComponent(state.tenantId)}&limit=5`, { headers }),
    ]);
    if (usageResponse.response.ok) renderUsageEvents(usageResponse.data);
    else dom.usageList.replaceChildren(emptyList(`用量读取失败：${errorFrom(usageResponse.data, usageResponse.text, usageResponse.status).message}`));
    if (auditResponse.response.ok) renderAuditEvents(auditResponse.data);
    else dom.auditList.replaceChildren(emptyList(`审计读取失败：${errorFrom(auditResponse.data, auditResponse.text, auditResponse.status).message}`));
  } catch (error) {
    dom.usageList.replaceChildren(emptyList(`分析服务不可用：${error.message}`));
    dom.auditList.replaceChildren(emptyList('分析服务不可用'));
  }
}

async function refreshHealth() {
  const chips = $$('.status-chip[data-service]');
  try {
    const response = await fetch('/api/health', { cache: 'no-store' });
    const data = await response.json();
    applyRuntimeMeta(data.meta);
    for (const chip of chips) {
      const service = chip.dataset.service;
      const info = data[service];
      const online = Boolean(info && info.ok);
      chip.classList.toggle('is-up', online);
      chip.classList.toggle('is-down', !online);
      chip.title = online ? '在线' : (info?.error || '未连接');
    }
  } catch {
    for (const chip of chips) {
      chip.classList.remove('is-up');
      chip.classList.add('is-down');
      chip.title = 'Demo UI 代理不可用';
    }
  }
}

function applyRuntimeMeta(meta) {
  if (!meta) return;
  if (meta.environment) dom.runtimeEnvironment.textContent = meta.environment;
  if (meta.profile) dom.runtimeProfile.textContent = meta.profile;
  if (meta.detail) dom.runtimeDetail.textContent = meta.detail;
  if (meta.note) dom.runtimeNote.textContent = meta.note;
  if (meta.footer) dom.runtimeFooter.textContent = meta.footer;
}

function setMode(mode) {
  state.mode = mode;
  for (const button of $$('.segmented-btn[data-mode]')) {
    const active = button.dataset.mode === mode;
    button.classList.toggle('is-active', active);
    button.setAttribute('aria-selected', String(active));
  }
  if (!dom.agentSend.disabled) {
    dom.agentSendLabel.textContent = mode === 'stream' ? '发送流式请求' : '发送请求';
  }
}

function initialize() {
  for (const tenantId of Object.keys(TENANTS)) {
    const option = document.createElement('option');
    option.value = tenantId;
    option.textContent = `${tenantId} · ${TENANTS[tenantId].label}`;
    dom.tenantSelect.append(option);
  }
  dom.tenantSelect.addEventListener('change', () => setTenant(dom.tenantSelect.value));
  for (const button of $$('.segmented-btn[data-mode]')) {
    button.addEventListener('click', () => setMode(button.dataset.mode));
  }
  dom.agentForm.addEventListener('submit', (event) => {
    event.preventDefault();
    void sendAgent();
  });
  dom.agentClear.addEventListener('click', () => {
    dom.agentBody.replaceChildren(el('p', 'placeholder', '点击「发送请求」，响应会出现在这里。'));
    setMeta([metaChip('尚未发送')]);
    showRaw('', '', false);
  });
  dom.toolForm.addEventListener('submit', (event) => {
    event.preventDefault();
    void sendTool();
  });
  dom.quotaRefresh.addEventListener('click', () => void loadQuota());
  dom.usageRefresh.addEventListener('click', () => void loadAnalytics());
  setMode('run');
  setTenant('t-10001', { initial: true });
  void refreshHealth();
  window.setInterval(() => void refreshHealth(), 15000);
}

initialize();
