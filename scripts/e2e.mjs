#!/usr/bin/env node
/**
 * Dependency-free smoke test for a running gateway (direct or through APISIX).
 * Usage:
 *   BASE_URL=http://localhost:8080 node scripts/e2e.mjs
 *   BASE_URL=http://localhost:9080 node scripts/e2e.mjs
 */
import assert from 'node:assert/strict';

const base = (process.env.BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const control = (process.env.CONTROL_URL || 'http://localhost:8081').replace(/\/$/, '');
const tenant = 't-10001';
const key = 'ak_live_demo_10001_primary';
const supportKey = 'ak_live_demo_10001_support';

const auth = {
  'X-Tenant-Id': tenant,
  'X-Access-Key': key,
  'X-Trace-Id': 'e2e-smoke-trace',
};

let passed = 0;
function ok(name, detail = '') {
  passed++;
  console.log(`PASS ${name}${detail ? ' - ' + detail : ''}`);
}

async function call(method, path, headers = {}, body = undefined, baseUrl = base) {
  const response = await fetch(baseUrl + path, {
    method,
    headers: {
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let data;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = text;
  }
  return { status: response.status, headers: response.headers, data, text };
}

async function readSse(response, timeoutMs = 15000) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  const abort = setTimeout(() => reader.cancel().catch(() => {}), timeoutMs);
  let text = '';
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      text += decoder.decode(value, { stream: true });
      if (text.includes('data: [DONE]') || text.includes('event: error')) break;
    }
  } finally {
    clearTimeout(abort);
    await reader.cancel().catch(() => {});
  }
  return text;
}

async function main() {
  console.log(`Agent Gateway E2E target: ${base}`);

  const unauth = await call('GET', '/v1/quota/info');
  assert.equal(unauth.status, 401);
  assert.equal(unauth.data.error.code, 'MISSING_CREDENTIALS');
  ok('missing credentials -> 401');

  const adminUnauth = await call('GET', '/admin/v1/policies/global', {}, undefined, control);
  assert.equal(adminUnauth.status, 401);
  ok('admin API without token -> 401', control);

  const run = await call('POST', '/v1/agent/run', auth, {
    agent_id: 'support-bot',
    input: 'How do I reset my password?',
    model: 'gpt-4o-mini',
    max_tokens: 64,
  });
  assert.equal(run.status, 200);
  assert.equal(run.data.tenant_id, tenant);
  assert.ok(run.data.usage && run.data.usage.total_tokens > 0, 'agent response must contain usage');
  assert.equal(run.headers.get('x-trace-id'), 'e2e-smoke-trace');
  ok('agent run + trace header', `total_tokens=${run.data.usage.total_tokens}`);

  const quota = await call('GET', '/v1/quota/info', auth);
  assert.equal(quota.status, 200);
  assert.equal(quota.data.tenant_id, tenant);
  assert.ok(quota.data.daily_token_limit > 0);
  assert.ok(quota.data.daily_token_used >= run.data.usage.total_tokens);
  ok('quota info', `used_tokens=${quota.data.daily_token_used}`);

  const tool = await call('POST', '/v1/tool/call', auth, {
    agent_id: 'support-bot',
    tool_name: 'search_knowledge',
    arguments: { query: 'password reset' },
  });
  assert.equal(tool.status, 200);
  assert.equal(tool.data.tool_name, 'search_knowledge');
  ok('tool call');

  const forbiddenAgent = await call('POST', '/v1/tool/call', auth, {
    agent_id: 'support-bot',
    tool_name: 'delete_account',
    arguments: { account_id: 'a1' },
  });
  assert.equal(forbiddenAgent.status, 403);
  assert.equal(forbiddenAgent.data.error.code, 'TOOL_NOT_ALLOWED_FOR_AGENT');
  ok('per-agent tool grant denies privilege escalation');

  const forbiddenScope = await call('POST', '/v1/tool/call', {
    'X-Tenant-Id': tenant,
    'X-Access-Key': supportKey,
  }, {
    agent_id: 'support-bot',
    tool_name: 'delete_account',
    arguments: { account_id: 'a1' },
  });
  assert.equal(forbiddenScope.status, 403);
  assert.equal(forbiddenScope.data.error.code, 'KEY_SCOPE_DENIED');
  ok('access-key scope denies tool');

  const sseResponse = await fetch(base + '/v1/agent/stream?agent_id=support-bot&input=hello&model=gpt-4o-mini&max_tokens=32', {
    headers: { ...auth, Accept: 'text/event-stream' },
  });
  assert.equal(sseResponse.status, 200);
  assert.match(sseResponse.headers.get('content-type') || '', /text\/event-stream/);
  const sseText = await readSse(sseResponse);
  assert.match(sseText, /event: usage/);
  assert.match(sseText, /data: \[DONE\]/);
  ok('agent SSE stream', `${sseText.length} bytes`);

  const llm = await call('POST', '/v1/llm/chat/completions', auth, {
    model: 'gpt-4o-mini',
    messages: [{ role: 'user', content: 'Say hello' }],
    max_tokens: 32,
  });
  assert.equal(llm.status, 200);
  assert.ok(llm.data.usage.total_tokens > 0);
  ok('LLM non-stream');

  const llmStreamResponse = await fetch(base + '/v1/llm/chat/completions', {
    method: 'POST',
    headers: { ...auth, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({
      model: 'gpt-4o-mini',
      messages: [{ role: 'user', content: 'Say hello' }],
      stream: true,
      max_tokens: 32,
    }),
  });
  assert.equal(llmStreamResponse.status, 200);
  const llmStreamText = await readSse(llmStreamResponse);
  assert.match(llmStreamText, /"usage":\{/);
  assert.match(llmStreamText, /data: \[DONE\]/);
  ok('LLM SSE stream');

  if (process.env.E2E_RATE_LIMIT === '1') {
    const burst = await Promise.all(Array.from({ length: 12 }, (_, index) => call('POST', '/v1/agent/run', {
      'X-Tenant-Id': 't-10002',
      'X-Access-Key': 'ak_live_demo_10002_primary',
    }, {
      agent_id: 'support-bot',
      input: `burst ${index}`,
      model: 'gpt-4o-mini',
      max_tokens: 16,
    })));
    const limited = burst.filter((result) => result.status === 429);
    assert.ok(limited.length > 0, 'burst should hit the free-tier QPS limit');
    assert.ok(limited.every((result) => result.data.error.code === 'RATE_LIMITED'));
    ok('tenant QPS rate limiting', `429=${limited.length}/${burst.length}`);
  }

  console.log(`\nE2E PASS: ${passed} checks passed against ${base}`);
}

main().catch((error) => {
  console.error(`E2E FAIL: ${error.message}`);
  process.exit(1);
});
