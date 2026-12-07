# Lumen artwork server (SteamGridDB proxy)

A Cloudflare Worker you own. It holds one SteamGridDB API key as a Worker secret, so Lumen gets SteamGridDB art (logos,
backgrounds, covers, icons) for games Steam doesn't cover without each player creating a key, and no key ships in the
APK (ADR-0015, D-6).

What it does:
- Opens only the read endpoints Lumen uses, with SteamGridDB's own v2 paths:
  - `GET /api/v2/search/autocomplete/<name>` (name up to 100 characters)
  - `GET /api/v2/games/steam/<steamAppId>`, `GET /api/v2/games/id/<gameId>`
  - `GET /api/v2/{grids|heroes|logos|icons}/game/<gameId>` with only `styles`, `dimensions`, `mimes`, `types`, `nsfw`,
    `humor`, `epilepsy`, `page` (values checked)
- Every request needs the header `X-Lumen-Client: 1`; anything else is refused before SteamGridDB is asked.
- Returns SteamGridDB's JSON unchanged. Image URLs point at SteamGridDB's CDN, so the worker never carries image bytes.
- Caches answers at the edge (Cache API): found art 7 days, an empty list or unknown game 1 day, errors never.
- Limits each IP to 120 requests a minute (Lumen asks at most about one a second).
- No CORS headers: Lumen is a native app, not a web page.
- SteamGridDB refusing the key or failing becomes a 502 (never cached); its rate limit is passed on as a 429.

## Deploy (one time, about 10 minutes)

You need Node.js 18 or newer on your PC (`node --version`).

1. Create a free Cloudflare account at https://dash.cloudflare.com/sign-up (no card needed for the Workers free plan).
2. Get a SteamGridDB API key: sign in at https://www.steamgriddb.com (Steam sign-in), then open
   https://www.steamgriddb.com/profile/preferences/api and generate a key. Use a key only for this server.
3. Install Wrangler and sign in:
   ```
   npm i -g wrangler
   wrangler login
   ```
   (`wrangler login` opens the browser to authorise your Cloudflare account.)
4. From this folder (`server/art-proxy`), store the key as a secret and deploy:
   ```
   cd server/art-proxy
   wrangler secret put SGDB_KEY
   wrangler deploy
   ```
   `wrangler secret put` asks for the value; paste the key. It is stored encrypted by Cloudflare and never written to a
   file here. `wrangler deploy` prints the address, e.g. `https://lumen-art.<your-account>.workers.dev`.
5. Check it (expects SteamGridDB's JSON for BALL x PIT, or `"success":false` with "Game not found"):
   ```
   curl -H "X-Lumen-Client: 1" https://lumen-art.<your-account>.workers.dev/api/v2/games/steam/2062430
   ```
6. Put the address into Lumen, either:
   - on the device: Settings > Art and Downloads > Art > Artwork server, enter or paste the address, Save; or
   - in a build, so it ships configured: `./gradlew :app:assembleRelease -Plumen.artServerUrl=https://lumen-art.<your-account>.workers.dev`
     (or the line `lumen.artServerUrl=https://...` in `~/.gradle/gradle.properties`). Players can still set their own.

A player's own SteamGridDB key (Settings > Art and Downloads > Art) always wins over the server.

Optional: Cloudflare's rate limiting binding gives a limit shared by all isolates in a location (the built-in one counts
per isolate). Uncomment the `[[ratelimits]]` block in `wrangler.toml` (Wrangler 4.36 or newer) and deploy again.

Optional: Cloudflare documents the Cache API as working on custom domains. If you see every request reaching SteamGridDB
on the `workers.dev` address (Workers dashboard > your worker > Logs or Metrics), add a custom domain under the worker's
Settings > Domains & Routes and use that address in Lumen.

## Costs

- Cloudflare Workers free plan: 100,000 requests a day (resets at 00:00 UTC; over that, requests fail with error 1027
  until the reset, nothing is billed), 10 ms CPU per request (this worker uses well under 1 ms), 50 subrequests per
  request (it makes at most 1). A Lumen device makes about 5 requests per game once, then only for games without a logo
  on a growing backoff, so the free plan covers far more players than a handful.
- SteamGridDB's API is free; its rate limit isn't published. Its terms allow personal, non-commercial use. Cached answers
  keep the load low.
- No cost unless you move to the paid Workers plan yourself.

## Rotate the key

1. Generate a new key on https://www.steamgriddb.com/profile/preferences/api (the old one stops working).
2. `wrangler secret put SGDB_KEY` and paste the new key. It takes effect at once; no `wrangler deploy` is needed.

Cached answers stay valid (they don't contain the key). If the address leaks and someone else uses up the quota, rename
the worker (`name` in `wrangler.toml`), deploy, and update the address in Lumen; then delete the old worker in the
dashboard.

## Test

`npm test` (or `node --test`): input validation, cache times, the rate limit and the request handling with Cloudflare's
cache and fetch replaced. No account or key needed.
