# CHAT LUFASH Voice Session Backend

Zero-dependency Node.js (>=20) backend that mints short-lived ephemeral OpenAI Realtime API client secrets and streams real voice previews without exposing `OPENAI_API_KEY` in the Android APK.

## Endpoints

- `GET /health` — Health status (never exposes secrets)
- `POST /voice/session` — Body: `{ "voice": "marin"|"coral"|"cedar"|"ash", "language": "auto"|"hi"|"en", "instructions": "..." }`
  - Returns: `{ "value": "ek_...", "expires_at": <unix>, "model": "gpt-realtime", "voice": "...", "sdp_url": "https://api.openai.com/v1/realtime/calls" }`
- `POST /voice/preview` — Same body; streams real `audio/mpeg` sample from OpenAI `gpt-4o-mini-tts`

## Environment Variables

Copy `.env.example` and configure on your host (Cloud Run, Railway, Fly.io, Render, etc.):

- `OPENAI_API_KEY` (required, server-only)
- `PORT` (default `8787`)
- `CHAT_LUFASH_AUTH_SECRET` (optional Bearer auth secret)
- `FIREBASE_PROJECT_ID` (default `gen-lang-client-0240932532` — verifies Android Google Sign-In Firebase ID tokens)
- `OPENAI_REALTIME_MODEL` (default `gpt-realtime`)
- `OPENAI_TTS_MODEL` (default `gpt-4o-mini-tts`)
- `ALLOWED_ORIGINS` (optional comma-separated web origins)

## Local Run & Test

```bash
npm test
PORT=8787 OPENAI_API_KEY=your_key CHAT_LUFASH_AUTH_SECRET=your_secret npm start
```

## Android Setup

After deploying behind HTTPS, set `VOICE_BACKEND_URL=https://your-service.example.com` in the AI Studio Secrets panel / root `.env` and rebuild the Android app.
