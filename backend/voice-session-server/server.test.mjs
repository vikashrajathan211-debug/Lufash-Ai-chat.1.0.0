import test from "node:test";
import assert from "node:assert/strict";
import {
  SUPPORTED_VOICES,
  validateSessionRequest,
  buildOpenAiSessionPayload,
  createVoiceServer,
} from "./server.mjs";

test("supported voices contains 4 distinct voices", () => {
  const keys = Object.keys(SUPPORTED_VOICES);
  assert.deepEqual(keys, ["marin", "coral", "cedar", "ash"]);
});

test("validateSessionRequest accepts supported voice and rejects unsupported voice", () => {
  const ok = validateSessionRequest({ voice: "marin", language: "hi", instructions: "Be warm." });
  assert.equal(ok.ok, true);
  assert.equal(ok.voice, "marin");
  assert.equal(ok.language, "hi");

  const bad = validateSessionRequest({ voice: "fake-voice", language: "en" });
  assert.equal(bad.ok, false);
  assert.equal(bad.status, 400);
  assert.equal(bad.error, "unsupported_voice");
});

test("buildOpenAiSessionPayload uses GA realtime session schema with voice under audio.output", () => {
  const payload = buildOpenAiSessionPayload({
    model: "gpt-realtime",
    voice: "cedar",
    language: "auto",
    instructions: "Be concise.",
    ttlSeconds: 60,
  });
  assert.equal(payload.session.type, "realtime");
  assert.equal(payload.session.model, "gpt-realtime");
  assert.equal(payload.session.audio.output.voice, "cedar");
  assert.equal(payload.session.audio.input.turn_detection.interrupt_response, true);
  assert.equal(payload.expires_after.seconds, 60);
});

test("server enforces auth, validates voice, and never leaks OPENAI_API_KEY", async () => {
  const fakeKey = "sk-test-never-leak-this-key-1234567890";
  const server = createVoiceServer({
    config: {
      port: 0,
      openaiApiKey: fakeKey,
      authSecret: "super-secret-auth",
      firebaseProjectId: "",
      realtimeModel: "gpt-realtime",
      ttsModel: "gpt-4o-mini-tts",
      sessionTtlSeconds: 60,
      rateLimitPerMin: 20,
      allowedOrigins: [],
    },
    fetchImpl: async () =>
      new Response(JSON.stringify({ value: "ek_ephemeral_test", expires_at: 1900000000 }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      }),
  });

  await new Promise((resolve) => server.listen(0, resolve));
  const { port } = server.address();
  const base = `http://127.0.0.1:${port}`;

  try {
    const health = await fetch(`${base}/health`).then((r) => r.json());
    assert.equal(health.status, "ok");
    assert.equal(health.openaiConfigured, true);
    assert.ok(!JSON.stringify(health).includes(fakeKey));

    const unauth = await fetch(`${base}/voice/session`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ voice: "marin", language: "en" }),
    });
    assert.equal(unauth.status, 401);

    const sessionRes = await fetch(`${base}/voice/session`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: "Bearer super-secret-auth",
      },
      body: JSON.stringify({ voice: "marin", language: "en" }),
    });
    assert.equal(sessionRes.status, 200);
    const data = await sessionRes.json();
    assert.equal(data.value, "ek_ephemeral_test");
    assert.equal(data.expires_at, 1900000000);
    assert.equal(data.voice, "marin");
    assert.equal(data.sdp_url, "https://api.openai.com/v1/realtime/calls");
    assert.ok(!JSON.stringify(data).includes(fakeKey));
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});
