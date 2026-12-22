#!/usr/bin/env node
/**
 * Local demo console server.
 *
 * Serves the static console and proxies the browser's same-origin calls to the
 * local gateway. Keeping the proxy here means the demo needs no CORS changes
 * in the production services and works with the default `local` profile.
 */
import http from 'node:http';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const publicDir = path.join(here, 'public');
const port = Number(process.env.DEMO_UI_PORT || 4173);
const host = process.env.DEMO_UI_HOST || '127.0.0.1';

const targets = {
  dataPlane: process.env.DATA_PLANE_URL || 'http://127.0.0.1:8080',
  controlPlane: process.env.CONTROL_PLANE_URL || 'http://127.0.0.1:8081',
  consumer: process.env.CONSUMER_URL || 'http://127.0.0.1:8082',
  mockUpstreams: process.env.MOCK_UPSTREAM_URL || 'http://127.0.0.1:8089',
};
const adminToken = process.env.DEMO_ADMIN_TOKEN || 'dev-admin-token';
const runtimeMeta = {
  environment: process.env.DEMO_ENVIRONMENT || '本地演示环境',
  profile: process.env.DEMO_PROFILE || 'local',
  detail: process.env.DEMO_DETAIL || 'H2 · HTTP events · Mock upstreams',
  note: process.env.DEMO_NOTE || '生产 profile 可切换 MySQL 8.4、Redis 7、Kafka、ClickHouse 与 APISIX 边缘。',
  footer: process.env.DEMO_FOOTER || 'Local profile：H2 + HTTP ingest。生产 profile：MySQL · Redis · Kafka · ClickHouse · APISIX。',
};

const mime = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
};

const proxyRules = [
  { prefix: '/v1', target: targets.dataPlane },
  { prefix: '/analytics', target: targets.consumer, admin: true },
  { prefix: '/admin', target: targets.controlPlane, admin: true },
];

function sendJson(res, status, payload) {
  if (res.writableEnded) return;
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

async function checkHealth(name, baseUrl) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 1500);
  try {
    const response = await fetch(`${baseUrl}/actuator/health`, { signal: controller.signal });
    return { name, ok: response.ok, status: response.status };
  } catch (error) {
    return { name, ok: false, status: 0, error: error.name === 'AbortError' ? 'timeout' : 'unreachable' };
  } finally {
    clearTimeout(timer);
  }
}

async function health(req, res) {
  const checks = await Promise.all([
    checkHealth('dataPlane', targets.dataPlane),
    checkHealth('controlPlane', targets.controlPlane),
    checkHealth('consumer', targets.consumer),
    checkHealth('mockUpstreams', targets.mockUpstreams),
  ]);
  sendJson(res, 200, {
    ...Object.fromEntries(checks.map((check) => [check.name, check])),
    meta: runtimeMeta,
  });
}

async function serveStatic(req, res) {
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    return sendJson(res, 405, { error: { code: 'METHOD_NOT_ALLOWED', message: 'Use GET' } });
  }
  const incoming = new URL(req.url, 'http://localhost');
  let pathname;
  try {
    pathname = decodeURIComponent(incoming.pathname);
  } catch {
    return sendJson(res, 400, { error: { code: 'BAD_URL', message: 'Invalid URL encoding' } });
  }
  if (pathname === '/') pathname = '/index.html';
  if (pathname === '/favicon.ico') {
    res.writeHead(204);
    return res.end();
  }

  const filePath = path.resolve(publicDir, `.${pathname}`);
  if (filePath !== publicDir && !filePath.startsWith(publicDir + path.sep)) {
    return sendJson(res, 403, { error: { code: 'FORBIDDEN', message: 'Not a demo UI asset' } });
  }

  try {
    const body = await readFile(filePath);
    const type = mime[path.extname(filePath).toLowerCase()] || 'application/octet-stream';
    res.writeHead(200, {
      'Content-Type': type,
      'Content-Length': body.length,
      'Cache-Control': pathname === '/index.html' ? 'no-store' : 'no-cache',
    });
    if (req.method === 'HEAD') return res.end();
    return res.end(body);
  } catch (error) {
    if (error.code === 'ENOENT' || error.code === 'EISDIR') {
      return sendJson(res, 404, { error: { code: 'NOT_FOUND', message: pathname } });
    }
    return sendJson(res, 500, { error: { code: 'ASSET_READ_ERROR', message: error.message } });
  }
}

function proxy(req, res, rule) {
  const incoming = new URL(req.url, 'http://localhost');
  const upstream = new URL(rule.target);
  const headers = { ...req.headers, host: upstream.host };
  if (rule.admin && !headers['x-admin-token']) headers['x-admin-token'] = adminToken;

  const request = http.request({
    protocol: upstream.protocol,
    hostname: upstream.hostname,
    port: upstream.port || 80,
    method: req.method,
    path: incoming.pathname + incoming.search,
    headers,
  }, (response) => {
    res.writeHead(response.statusCode || 502, response.headers);
    response.pipe(res);
  });

  request.on('error', (error) => {
    if (!res.headersSent) {
      sendJson(res, 502, {
        error: {
          code: 'DEMO_UI_BACKEND_UNAVAILABLE',
          message: `${upstream.origin} 无法连接。请确认对应服务已启动：${error.message}`,
        },
      });
    } else if (!res.writableEnded) {
      res.end();
    }
  });
  req.on('aborted', () => request.destroy());
  res.on('close', () => {
    if (!res.writableEnded) request.destroy();
  });
  req.pipe(request);
}

const server = http.createServer(async (req, res) => {
  try {
    const incoming = new URL(req.url, 'http://localhost');
    if (incoming.pathname === '/api/health') {
      return await health(req, res);
    }
    const rule = proxyRules.find((candidate) => incoming.pathname === candidate.prefix
      || incoming.pathname.startsWith(`${candidate.prefix}/`));
    if (rule) return proxy(req, res, rule);
    return await serveStatic(req, res);
  } catch (error) {
    console.error('[demo-ui] request failed', error);
    if (!res.headersSent) {
      sendJson(res, 500, { error: { code: 'DEMO_UI_INTERNAL_ERROR', message: error.message } });
    } else if (!res.writableEnded) {
      res.end();
    }
  }
});

server.listen(port, host, () => {
  console.log(`Agent Gateway demo UI: http://${host === '0.0.0.0' ? 'localhost' : host}:${port}`);
  console.log(`data-plane=${targets.dataPlane} control-plane=${targets.controlPlane}`);
  console.log(`consumer=${targets.consumer} mock-upstreams=${targets.mockUpstreams}`);
});
