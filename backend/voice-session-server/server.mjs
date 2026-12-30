import http from "node:http";
import crypto from "node:crypto";

export const SUPPORTED_VOICES = Object.freeze({
  marin: { id: "marin", label: "Female Natural", description: "Clear, natural, warm female-leaning conversational voice." },
  coral: { id: "coral", label: "Female Expressive", description: "Bright, warm, expressive conversational voice that adapts to tone." },
  cedar: { id: "cedar", label: "Male Natural", description: "Steady, grounded, natural male-leaning conversational voice." },
  ash: { id: "ash", label: "Male Deep", description: "Clear, calm, lower-register conversational voice." },
});

export const SUPPORTED_LANGUAGES = new Set(["auto", "hi", "en"]);

const PREVIEW_SAMPLES = Object.freeze({
  hi: "नमस्ते! मैं चैट लुफाश हूँ। आज मैं आपकी क्या मदद कर सकती हूँ?",
  en: "Hello! I'm Chat Lufash. Let's talk in real time whenever you're ready.",
  auto: "Hello! नमस्ते! I'm Chat Lufash — ready to talk in English, Hindi, or Hinglish.",
});

const OPENAI_CLIENT_SECRETS_URL = "https://api.openai.com/v1/realtime/client_secrets";
const OPENAI_REALTIME_CALLS_URL = "https://api.openai.com/v1/realtime/calls";
const OPENAI_SPEECH_URL = "https://api.openai.com/v1/audio/speech";
const FIREBASE_CERTS_URL = "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com";

const MAX_BODY_BYTES = 16 * 1024;
const MAX_INSTRUCTIONS_LEN = 2000;

let cachedCerts = { certs: null, expiresAtMs: 0 };
const rateBuckets = new Map();

export function loadConfig(env = process.env) {
  return {
    port: parsePositiveInt(env.PORT, 8787),
    openaiApiKey: (env.OPENAI_API_KEY || "").trim(),
    authSecret: (env.CHAT_LUFASH_AUTH_SECRET || "").trim(),
    firebaseProjectId: (env.FIREBASE_PROJECT_ID || "").trim(),
    realtimeModel: (env.OPENAI_REALTIME_MODEL || "gpt-realtime").trim(),
    ttsModel: (env.OPENAI_TTS_MODEL || "gpt-4o-mini-tts").trim(),
    sessionTtlSeconds: Math.min(300, Math.max(15, parsePositiveInt(env.SESSION_TTL_SECONDS, 60))),
    rateLimitPerMin: Math.min(120, Math.max(5, parsePositiveInt(env.RATE_LIMIT_PER_MIN, 20))),
    allowedOrigins: (env.ALLOWED_ORIGINS || "")
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean),
  };
}

function parsePositiveInt(raw, fallback) {
  const n = Number.parseInt(String(raw ?? ""), 10);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

export function safeEqualStrings(a, b) {
  const bufA = Buffer.from(String(a), "utf8");
  const bufB = Buffer.from(String(b), "utf8");
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

export function checkRateLimit(key, limitPerMin, nowMs = Date.now()) {
  const windowMs = 60_000;
  const entry = rateBuckets.get(key) || [];
  const fresh = entry.filter((t) => nowMs - t < windowMs);
  if (fresh.length >= limitPerMin) {
    rateBuckets.set(key, fresh);
    const retryAfterSec = Math.max(1, Math.ceil((windowMs - (nowMs - fresh[0])) / 1000));
    return { allowed: false, retryAfterSec };
  }
  fresh.push(nowMs);
  rateBuckets.set(key, fresh);
  // Opportunistic pruning to prevent unbounded growth
  if (rateBuckets.size > 5000) {
    for (const [k, list] of rateBuckets) {
      if (list.every((t) => nowMs - t >= windowMs)) rateBuckets.delete(k);
    }
  }
  return { allowed: true, retryAfterSec: 0 };
}

export function validateSessionRequest(body) {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return { ok: false, status: 400, error: "invalid_body", message: "Request body must be a JSON object." };
  }
  const voice = typeof body.voice === "string" ? body.voice.trim().toLowerCase() : "marin";
  if (!Object.prototype.hasOwnProperty.call(SUPPORTED_VOICES, voice)) {
    return {
      ok: false,
      status: 400,
      error: "unsupported_voice",
      message: `Unsupported voice "${voice}". Supported voices: ${Object.keys(SUPPORTED_VOICES).join(", ")}.`,
    };
  }
  const language = typeof body.language === "string" ? body.language.trim().toLowerCase() : "auto";
  if (!SUPPORTED_LANGUAGES.has(language)) {
    return {
      ok: false,
      status: 400,
      error: "unsupported_language",
      message: `Unsupported language "${language}". Supported values: auto, hi, en.`,
    };
  }
  let instructions = "";
  if (body.instructions !== undefined) {
    if (typeof body.instructions !== "string") {
      return { ok: false, status: 400, error: "invalid_instructions", message: "instructions must be a string." };
    }
    instructions = body.instructions.trim().slice(0, MAX_INSTRUCTIONS_LEN);
  }
  return { ok: true, voice, language, instructions };
}

export function buildOpenAiSessionPayload({ model, voice, language, instructions, ttlSeconds }) {
  const langRule =
    language === "hi"
      ? "Respond primarily in natural, warm conversational Hindi."
      : language === "en"
        ? "Respond in clear, warm, natural conversational English."
        : "Automatically detect the user's language (Hindi, Hinglish, or English) and mirror it naturally.";

  const combinedInstructions = [
    instructions || "You are Chat Lufash, a helpful, warm, concise real-time voice assistant.",
    langRule,
    "Keep spoken replies natural, concise, and conversational without markdown symbols or code fences unless asked.",
  ].join("\n\n");

  return {
    expires_after: { anchor: "created_at", seconds: ttlSeconds },
    session: {
      type: "realtime",
      model,
      output_modalities: ["audio"],
      instructions: combinedInstructions,
      audio: {
        input: {
          transcription: { model: "gpt-4o-mini-transcribe" },
          turn_detection: {
            type: "server_vad",
            create_response: true,
            interrupt_response: true,
          },
        },
        output: {
          voice,
        },
      },
    },
  };
}

function base64UrlDecode(str) {
  const normalized = str.replace(/-/g, "+").replace(/_/g, "/");
  const pad = normalized.length % 4 === 0 ? "" : "=".repeat(4 - (normalized.length % 4));
  return Buffer.from(normalized + pad, "base64");
}

async function getFirebaseCerts(fetchImpl = fetch) {
  const now = Date.now();
  if (cachedCerts.certs && now < cachedCerts.expiresAtMs) {
    return cachedCerts.certs;
  }
  const resp = await fetchImpl(FIREBASE_CERTS_URL);
  if (!resp.ok) {
    throw new Error(`Unable to fetch Firebase public certificates (HTTP ${resp.status}).`);
  }
  const certs = await resp.json();
  const cc = resp.headers.get("cache-control") || "";
  const maxAgeMatch = /max-age=(\d+)/i.exec(cc);
  const ttlMs = (maxAgeMatch ? Number.parseInt(maxAgeMatch[1], 10) : 3600) * 1000;
  cachedCerts = { certs, expiresAtMs: now + Math.max(60_000, ttlMs) };
  return certs;
}

export async function verifyFirebaseIdToken(token, projectId, fetchImpl = fetch) {
  if (!token || !projectId) return null;
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  let header, payload;
  try {
    header = JSON.parse(base64UrlDecode(parts[0]).toString("utf8"));
    payload = JSON.parse(base64UrlDecode(parts[1]).toString("utf8"));
  } catch {
    return null;
  }
  if (header.alg !== "RS256" || typeof header.kid !== "string") return null;
  const nowSec = Math.floor(Date.now() / 1000);
  if (payload.aud !== projectId) return null;
  if (payload.iss !== `https://securetoken.google.com/${projectId}`) return null;
  if (typeof payload.sub !== "string" || payload.sub.length === 0 || payload.sub.length > 128) return null;
  if (typeof payload.exp !== "number" || payload.exp <= nowSec) return null;
  if (typeof payload.iat !== "number" || payload.iat > nowSec + 60) return null;

  const certs = await getFirebaseCerts(fetchImpl);
  const certPem = certs[header.kid];
  if (!certPem) return null;

  const signingInput = Buffer.from(`${parts[0]}.${parts[1]}`, "utf8");
  const signature = base64UrlDecode(parts[2]);
  const valid = crypto.verify("RSA-SHA256", signingInput, certPem, signature);
  if (!valid) return null;
  return { subject: `fb:${payload.sub}` };
}

export async function authenticateRequest(req, config, fetchImpl = fetch) {
  const hasAnyAuth = Boolean(config.authSecret || config.firebaseProjectId);
  if (!hasAnyAuth) {
    return {
      ok: false,
      status: 503,
      error: "auth_not_configured",
      message: "Backend authentication is not configured. Set CHAT_LUFASH_AUTH_SECRET or FIREBASE_PROJECT_ID.",
    };
  }

  const authHeader = String(req.headers.authorization || "");
  const bearerToken = authHeader.toLowerCase().startsWith("bearer ")
    ? authHeader.slice(7).trim()
    : "";

  if (config.authSecret && bearerToken && safeEqualStrings(bearerToken, config.authSecret)) {
    return { ok: true, subject: "shared_secret" };
  }

  const fbHeaderToken = String(req.headers["x-firebase-id-token"] || "").trim();
  const candidateJwt = fbHeaderToken || (bearerToken.split(".").length === 3 ? bearerToken : "");
  if (config.firebaseProjectId && candidateJwt) {
    try {
      const verified = await verifyFirebaseIdToken(candidateJwt, config.firebaseProjectId, fetchImpl);
      if (verified) return { ok: true, subject: verified.subject };
    } catch {
      return { ok: false, status: 502, error: "auth_verification_failed", message: "Unable to verify Firebase ID token." };
    }
  }

  return { ok: false, status: 401, error: "unauthorized", message: "Valid authentication credential required." };
}

function setSecurityHeaders(res, req, config) {
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("X-Content-Type-Options", "nosniff");
  res.setHeader("Referrer-Policy", "no-referrer");
  const origin = req.headers.origin;
  if (origin && config.allowedOrigins.includes(origin)) {
    res.setHeader("Access-Control-Allow-Origin", origin);
    res.setHeader("Vary", "Origin");
    res.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Firebase-Id-Token");
    res.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  }
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let total = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        reject(Object.assign(new Error("Payload too large."), { status: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (chunks.length === 0) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch {
        reject(Object.assign(new Error("Invalid JSON body."), { status: 400 }));
      }
    });
    req.on("error", reject);
  });
}

function getClientIp(req) {
  const xff = String(req.headers["x-forwarded-for"] || "").split(",")[0].trim();
  return xff || req.socket.remoteAddress || "unknown";
}

function sanitizeUpstreamMessage(raw) {
  return String(raw || "Upstream request failed.")
    .replace(/sk-[A-Za-z0-9_-]{10,}/g, "[redacted]")
    .replace(/[A-Za-z0-9_-]{40,}/g, "[redacted]")
    .slice(0, 220);
}

export function createVoiceServer({ config = loadConfig(), fetchImpl = fetch } = {}) {
  return http.createServer(async (req, res) => {
    setSecurityHeaders(res, req, config);
    const url = new URL(req.url || "/", "http://localhost");
    const method = (req.method || "GET").toUpperCase();

    if (method === "OPTIONS") {
      res.writeHead(204);
      res.end();
      return;
    }

    if (method === "GET" && url.pathname === "/health") {
      sendJson(res, 200, {
        status: "ok",
        openaiConfigured: Boolean(config.openaiApiKey),
        authConfigured: Boolean(config.authSecret || config.firebaseProjectId),
        supportedVoices: Object.keys(SUPPORTED_VOICES),
      });
      return;
    }

    if (method === "POST" && (url.pathname === "/voice/session" || url.pathname === "/voice/preview")) {
      if (!config.openaiApiKey) {
        sendJson(res, 503, {
          error: "openai_not_configured",
          message: "OPENAI_API_KEY is not configured on the voice backend.",
        });
        return;
      }

      const auth = await authenticateRequest(req, config, fetchImpl);
      if (!auth.ok) {
        sendJson(res, auth.status, { error: auth.error, message: auth.message });
        return;
      }

      const rateKey = `${auth.subject}:${getClientIp(req)}:${url.pathname}`;
      const limit = url.pathname === "/voice/preview" ? config.rateLimitPerMin + 10 : config.rateLimitPerMin;
      const rate = checkRateLimit(rateKey, limit);
      if (!rate.allowed) {
        res.setHeader("Retry-After", String(rate.retryAfterSec));
        sendJson(res, 429, {
          error: "rate_limited",
          message: "Too many voice session requests. Please wait a moment and retry.",
        });
        return;
      }

      let body;
      try {
        body = await readJsonBody(req);
      } catch (err) {
        sendJson(res, err.status || 400, { error: "bad_request", message: err.message });
        return;
      }

      const validated = validateSessionRequest(body);
      if (!validated.ok) {
        sendJson(res, validated.status, { error: validated.error, message: validated.message });
        return;
      }

      if (url.pathname === "/voice/session") {
        try {
          const payload = buildOpenAiSessionPayload({
            model: config.realtimeModel,
            voice: validated.voice,
            language: validated.language,
            instructions: validated.instructions,
            ttlSeconds: config.sessionTtlSeconds,
          });
          const upstream = await fetchImpl(OPENAI_CLIENT_SECRETS_URL, {
            method: "POST",
            headers: {
              Authorization: `Bearer ${config.openaiApiKey}`,
              "Content-Type": "application/json",
            },
            body: JSON.stringify(payload),
          });
          const text = await upstream.text();
          if (!upstream.ok) {
            let upstreamMsg = `OpenAI returned HTTP ${upstream.status}.`;
            try {
              const parsedErr = JSON.parse(text);
              if (parsedErr?.error?.message) upstreamMsg = sanitizeUpstreamMessage(parsedErr.error.message);
            } catch {
              // ignore non-JSON error body
            }
            sendJson(res, upstream.status === 429 ? 429 : 502, {
              error: "upstream_error",
              message: upstreamMsg,
            });
            return;
          }
          const secret = JSON.parse(text);
          if (!secret?.value || !secret?.expires_at) {
            sendJson(res, 502, { error: "invalid_upstream_response", message: "OpenAI did not return a client secret." });
            return;
          }
          sendJson(res, 200, {
            value: secret.value,
            expires_at: secret.expires_at,
            model: config.realtimeModel,
            voice: validated.voice,
            sdp_url: OPENAI_REALTIME_CALLS_URL,
          });
        } catch {
          sendJson(res, 502, { error: "session_creation_failed", message: "Failed to contact OpenAI Realtime API." });
        }
        return;
      }

      // POST /voice/preview — real OpenAI Audio Speech preview for the selected voice
      try {
        const sampleText = PREVIEW_SAMPLES[validated.language] || PREVIEW_SAMPLES.auto;
        const upstream = await fetchImpl(OPENAI_SPEECH_URL, {
          method: "POST",
          headers: {
            Authorization: `Bearer ${config.openaiApiKey}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify({
            model: config.ttsModel,
            voice: validated.voice,
            input: sampleText,
            response_format: "mp3",
          }),
        });
        if (!upstream.ok) {
          sendJson(res, upstream.status === 429 ? 429 : 502, {
            error: "preview_failed",
            message: `OpenAI speech preview failed (HTTP ${upstream.status}).`,
          });
          return;
        }
        const audioBuffer = Buffer.from(await upstream.arrayBuffer());
        res.writeHead(200, {
          "Content-Type": "audio/mpeg",
          "Content-Length": audioBuffer.length,
        });
        res.end(audioBuffer);
      } catch {
        sendJson(res, 502, { error: "preview_error", message: "Failed to generate voice preview." });
      }
      return;
    }

    sendJson(res, 404, { error: "not_found", message: "Route not found." });
  });
}

const isMain = process.argv[1] && import.meta.url === `file://${process.argv[1]}`;
if (isMain) {
  const config = loadConfig();
  const server = createVoiceServer({ config });
  server.listen(config.port, () => {
    console.log(
      `CHAT LUFASH voice-session-server listening on :${config.port} ` +
        `(openai=${Boolean(config.openaiApiKey)}, secretAuth=${Boolean(config.authSecret)}, firebaseAuth=${Boolean(config.firebaseProjectId)})`
    );
  });
}

