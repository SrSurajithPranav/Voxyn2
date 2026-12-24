/**
 * VOXYN Gateway Proxy — zero-dependency Node.js backend scaffold replacing
 * the bare local groq-proxy.js script.
 *
 * Features:
 *   - Client Bearer token auth (VOXYN_CLIENT_TOKENS comma-separated)
 *   - Per-client sliding-window rate limiting (RATE_LIMIT_PER_MIN, default 60)
 *   - Request body size cap (256 KB)
 *   - /health liveness endpoint
 *   - Strict field allowlist forwarded to Groq upstream
 *   - Privacy-safe usage logging (never logs prompts or API keys)
 */
const http = require("http");

const PORT = Number(process.env.PORT || 5901);
const HOST = process.env.HOST || "127.0.0.1";
const UPSTREAM_URL = process.env.UPSTREAM_URL || "https://api.groq.com/openai/v1/chat/completions";
const UPSTREAM_API_KEY = process.env.GROQ_API_KEY || process.env.UPSTREAM_API_KEY || "";
const RATE_LIMIT_PER_MIN = Number(process.env.RATE_LIMIT_PER_MIN || 60);
const MAX_BODY_BYTES = 256 * 1024;
const WINDOW_MS = 60_000;

const ALLOWED_TOKENS = new Set(
  (process.env.VOXYN_CLIENT_TOKENS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean)
);

const ALLOWED_FIELDS = [
  "model",
  "messages",
  "input",
  "instructions",
  "max_tokens",
  "max_output_tokens",
  "reasoning",
  "temperature",
  "top_p",
  "tools",
  "tool_choice",
  "parallel_tool_calls",
  "text",
];

// clientKey -> array of epoch ms timestamps within current window
const rateBuckets = new Map();

function checkRateLimit(clientKey) {
  const now = Date.now();
  const cutoff = now - WINDOW_MS;
  const recent = (rateBuckets.get(clientKey) || []).filter((ts) => ts > cutoff);
  if (recent.length >= RATE_LIMIT_PER_MIN) {
    rateBuckets.set(clientKey, recent);
    return { allowed: false, retryAfterSec: Math.ceil((recent[0] + WINDOW_MS - now) / 1000) };
  }
  recent.push(now);
  rateBuckets.set(clientKey, recent);
  return { allowed: true, retryAfterSec: 0 };
}

function sendJson(res, status, payload, extraHeaders = {}) {
  res.writeHead(status, {
    "Content-Type": "application/json",
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "Authorization, Content-Type",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    ...extraHeaders,
  });
  res.end(JSON.stringify(payload));
}

function authenticate(req) {
  if (ALLOWED_TOKENS.size === 0) return { ok: true, clientId: "local-dev" };
  const auth = req.headers.authorization || "";
  if (!auth.startsWith("Bearer ")) return { ok: false, clientId: null };
  const token = auth.slice(7).trim();
  if (!ALLOWED_TOKENS.has(token)) return { ok: false, clientId: null };
  return { ok: true, clientId: token.slice(0, 8) };
}

const server = http.createServer(async (req, res) => {
  const startedAt = Date.now();

  if (req.method === "OPTIONS") {
    res.writeHead(204, {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Headers": "Authorization, Content-Type",
      "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    });
    return res.end();
  }

  if (req.url === "/health" && req.method === "GET") {
    return sendJson(res, 200, {
      status: "ok",
      authEnabled: ALLOWED_TOKENS.size > 0,
      rateLimitPerMin: RATE_LIMIT_PER_MIN,
      upstreamConfigured: Boolean(UPSTREAM_API_KEY),
    });
  }

  if ((req.url !== "/v1/chat/completions" && req.url !== "/v1/responses") || req.method !== "POST") {
    return sendJson(res, 404, { error: { message: "Not found" } });
  }

  const auth = authenticate(req);
  if (!auth.ok) {
    return sendJson(res, 401, { error: { message: "Unauthorized" } });
  }

  const limit = checkRateLimit(auth.clientId);
  if (!limit.allowed) {
    return sendJson(
      res,
      429,
      { error: { message: "Rate limit exceeded" } },
      { "Retry-After": String(limit.retryAfterSec) }
    );
  }

  if (!UPSTREAM_API_KEY) {
    return sendJson(res, 503, { error: { message: "Upstream API key not configured" } });
  }

  let size = 0;
  const chunks = [];
  req.on("data", (chunk) => {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) {
      req.destroy();
      return;
    }
    chunks.push(chunk);
  });

  req.on("end", async () => {
    if (size > MAX_BODY_BYTES) {
      return sendJson(res, 413, { error: { message: "Payload too large" } });
    }

    try {
      const incoming = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      const sanitized = {};
      for (const field of ALLOWED_FIELDS) {
        if (incoming[field] !== undefined) sanitized[field] = incoming[field];
      }

      const upstreamRes = await fetch(UPSTREAM_URL, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${UPSTREAM_API_KEY}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(sanitized),
      });

      const bodyText = await upstreamRes.text();
      res.writeHead(upstreamRes.status, {
        "Content-Type": upstreamRes.headers.get("content-type") || "application/json",
      });
      res.end(bodyText);

      console.log(
        JSON.stringify({
          event: "proxy_request",
          client: auth.clientId,
          path: req.url,
          status: upstreamRes.status,
          latencyMs: Date.now() - startedAt,
        })
      );
    } catch (err) {
      return sendJson(res, 502, { error: { message: err.message || "Upstream failure" } });
    }
  });
});

if (require.main === module) {
  server.listen(PORT, HOST, () => {
    console.log(`VOXYN gateway proxy listening on http://${HOST}:${PORT}`);
  });
}

module.exports = { server, checkRateLimit };
