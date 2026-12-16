# Vikey Voice relay (`voice.vikey.app`)

A Cloudflare Worker (`vikey-voice`) that relays the Vikey iOS app's live dictation audio to OpenAI's realtime
transcription API with **our** OpenAI key. Only for users with a Vikey Voice App Store subscription, or a small
free allowance. It meters seconds of audio per user in D1 (`vikey-voice`).

```
iOS app ──wss──▶ voice.vikey.app/v1/realtime ──wss──▶ api.openai.com/v1/realtime?intent=transcription
         (StoreKit JWS)        │ verify JWS, pick plan, meter, cut off
                               └──▶ D1 vikey-voice: usage(key, period, seconds)
```

## Contract with the app

Both endpoints take these headers:

- `Authorization: Bearer <JWS>`: a StoreKit 2 subscription transaction (`Transaction.jwsRepresentation`), or the
  `AppTransaction.jwsRepresentation` when the user has no subscription.
- `X-Vikey-Install: <uuid>`: the device id the free plan is bound to. Send `AppStore.deviceVerificationID`
  (`uuidString`). That is the identifier Apple's device check is defined on; on iOS it should be the same value as
  `UIDevice.identifierForVendor`. Required for the free plan, ignored for subscriptions.

### Who gets what

The JWS must be signed by Apple: `alg` ES256, `x5c` = [leaf, intermediate, root], the root exactly Apple Root
CA - G3 (SHA-256 `63343abf…3e9179`, pinned in `src/apple.ts`), intermediate signed by the root and a CA, leaf signed
by the intermediate, Apple's marker OIDs (leaf `1.2.840.113635.100.6.11.1`, intermediate
`1.2.840.113635.100.6.2.1`), the JWS signature verified with the leaf key. The certificates must have been valid at
the payload's `signedDate` (which can't be in the future). `bundleId` must be `com.devuap.vikey.ios`.

| JWS | Allowance | usage key | period |
|---|---|---|---|
| Production `…voice.weekly` | 50 min per renewal period | `sub:<transactionId>` | `p` |
| Production `…voice.monthly` | 200 min per renewal period | `sub:<transactionId>` | `p` |
| Production `…voice.yearly` | 200 min per calendar month (UTC) | `sub:<originalTransactionId>` | `YYYY-MM` |
| Any Sandbox subscription (TestFlight, sandbox accounts) | 30 min per calendar month (UTC) | `sandbox:<originalTransactionId>` | `YYYY-MM` |
| AppTransaction (no subscription), bound to the device | 30 min, lifetime | `free:<appTransactionId>`, else `free:device:<X-Vikey-Install, lowercased>` | `lifetime` |

A subscription must not be expired (`expiresDate` > now) or revoked (`revocationDate`).

The free plan is bound to the device, so one AppTransaction JWS can't be replayed with made-up install ids
(`appTransactionId` only exists from iOS 18.4; the app supports iOS 17). Apple's documented check
([AppStore.deviceVerificationID](https://developer.apple.com/documentation/storekit/appstore/deviceverificationid)):

```
base64decode(deviceVerification) == SHA-384( UTF-8( lowercase(deviceVerificationNonce) + lowercase(X-Vikey-Install) ) )
```

Both parts are UUID strings (36 characters), nonce first, no separator. Only this form is accepted (not raw UUID
bytes). A missing or non-UUID header → 401 `missing_install_id`; no match → 401 `device_mismatch`. Test vector:
nonce `6a1f0b1e-62a5-4b7c-9d1c-0d5a3d6f8e2b`, device `5F0C1A2E-8B7D-4C3F-9A1E-2D4B6C8E0F13` →
`PUyQJyN+6s4nwauIbT3htvdxgpbx/OCsaXOkRk9dyEHMGWEbG3dRqo+KJNMM3Slz`. A reinstall can give a new id, and with it
a new free allowance when there's no `appTransactionId`; that's accepted.

Anything else (bad
signature, wrong bundle, unknown production product, a one-time purchase, …) → HTTP 401 with
`{"error":"unauthorized","reason":"…"}`. All limits live in one object: `LIMITS` in `src/config.ts`.

### `GET /v1/usage`

```json
{"plan":"weekly|monthly|yearly|sandbox|free","used_seconds":12.3,"limit_seconds":3000,"period_ends":"2027-01-01T00:00:00.000Z"}
```

`period_ends` is when the allowance starts over: the subscription's `expiresDate` for weekly/monthly, the start of
next UTC month for yearly/sandbox, `null` for free.

### `wss://voice.vikey.app/v1/realtime`

- Bad or missing JWS: the upgrade is refused with HTTP 401.
- No minutes left: the socket is accepted, gets
  `{"type":"error","error":{"code":"vikey_quota","message":"…"}}` and is closed.
- Otherwise the client first gets `{"type":"vikey.usage", …same fields as /v1/usage}`, and the relay connects to
  OpenAI and sends its own session config right away:
  `{"type":"session.update","session":{"type":"transcription","audio":{"input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"model":"gpt-live-transcribe","languages":["vi","en"]},"turn_detection":null}}}}`.
  OpenAI answers `session.updated`, which the app can take as "ready".
- Client → OpenAI: only `input_audio_buffer.append`, `input_audio_buffer.commit`, `input_audio_buffer.clear` (JSON
  text frames, rebuilt with only `type`, `audio`, `event_id`). Everything else is dropped silently, including the
  app's own `session.update` (so a client can't pick a pricier model). Events sent before OpenAI is connected are
  queued in order.
- OpenAI → client: every event, unchanged (OpenAI's `error` events included).
- Metering: seconds = base64-decoded bytes of each forwarded `append` / 48000 (PCM16 mono 24 kHz). Written to D1
  every 10 s of audio and on any close, each second once (atomic `INSERT … ON CONFLICT DO UPDATE SET seconds =
  seconds + ?`).
- Out of minutes mid-session: the relay stops taking audio, commits what OpenAI already has and waits (up to 3 s)
  for its final `…transcription.completed`, so the last words still reach the app, then sends `vikey_quota` and
  closes both sockets.
- One session is capped at 10 minutes of audio: same flow, with error code `vikey_session_limit`.
- OpenAI can't be reached (or takes over 10 s): `{"type":"error","error":{"code":"vikey_upstream",…}}`, then close.
- Either side closing closes the other.
- Any other path: 404.

Several sessions at once on the same key each see the others' usage at every D1 write (the write returns the new
total), so together they can go past the limit by at most ~10 s each.

## Code

- `src/index.ts`: production entry (pins Apple's root).
- `src/handler.ts`: routes + auth. `src/apple.ts`: JWS verification. `src/plans.ts`: plan/key/period/limit.
- `src/events.ts`: client event allowlist + metering math. `src/relay.ts`: the WebSocket relay. `src/usage.ts`: D1.
- `src/config.ts`: limits, bundle id, the session config, OpenAI URL.
- `migrations/`: D1 schema.

## Tests

```sh
npm install
npm test            # vitest inside workerd (local D1): JWS, plans, allowlist, metering, relay, routes
npm run typecheck
```

The tests make their own certificate chain (root → intermediate → leaf with Apple's OIDs) with WebCrypto; the
root fingerprint is injected through `createHandler({ rootFingerprint })`.

Real end-to-end against OpenAI, locally only: `test/e2e/e2e.ts` starts `wrangler dev` with
`test/e2e/wrangler.toml` (an entry that trusts the self-made test root; it is never deployed, and its D1 id is a
placeholder so a deploy would fail), streams a WAV through the relay and checks transcription + metering:

```sh
say -o x.aiff "xin chào" && afconvert -f WAVE -d LEI16@24000 -c 1 x.aiff x.wav
OPENAI_API_KEY=$(grep '^OPENAI_API_KEY=' ~/.secrets/openai_key | cut -d= -f2-) npm run e2e -- x.wav
```

The iOS app against the same local relay, in the simulator: `test/e2e/serve.ts` keeps it running and prints a
free-plan JWS and install id for a Debug build's launch arguments. `POST /__fill` (that local entry only, same
headers as `/v1/usage`) uses up the minutes, to try the out-of-minutes path.

```sh
OPENAI_API_KEY=sk-... npx tsx test/e2e/serve.ts      # prints BASE, INSTALL, JWS
xcrun simctl launch <sim> com.devuap.vikey.ios -VoiceRelayBase <BASE> -VoiceRelayJWS <JWS> -VoiceRelayInstall <INSTALL>
curl -X POST <BASE>/__fill -H "Authorization: Bearer <JWS>" -H "X-Vikey-Install: <INSTALL>"
```

## Deploy

Cloudflare account "dedicated" (`~/.secrets/cloudflare_dedicated` holds `CLOUDFLARE_ACCOUNT_ID` and
`CLOUDFLARE_API_TOKEN`).

```sh
set -a; . ~/.secrets/cloudflare_dedicated; set +a
npx wrangler d1 migrations apply vikey-voice --remote   # only when migrations/ changed
npx wrangler deploy
```

## Read usage

```sh
npx wrangler d1 execute vikey-voice --remote --command "SELECT * FROM usage ORDER BY updated_at DESC LIMIT 20"
```

Logs: `npx wrangler tail vikey-voice` (each session ends with a `session_end` line: plan, seconds, used, limit,
error).

## Swap the OpenAI key

It's a plain Worker secret. Pipe the new key in (never echo it):

```sh
set -a; . ~/.secrets/cloudflare_dedicated; set +a
grep '^OPENAI_API_KEY=' ~/.secrets/openai_key | cut -d= -f2- | tr -d '\n' | npx wrangler secret put OPENAI_API_KEY
```

It takes effect for new sessions right away; no redeploy needed.
