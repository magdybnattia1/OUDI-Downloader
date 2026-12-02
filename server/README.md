# OUDI Downloader API

Node.js service with two jobs:

1. Inspect **direct media-file URLs** that the source permits users to download
   (`GET /api/inspect?url=...`, unchanged behaviour).
2. **YouTube downloading** via [yt-dlp](https://github.com/yt-dlp/yt-dlp) +
   ffmpeg (new):
   - `GET /api/youtube/inspect?url=<youtube page url>` — accepts
     `youtube.com/watch`, `youtu.be`, `/shorts`, `/live`, `/embed` and
     `music.youtube.com` links and returns the video title, thumbnail and a
     format list in the same `{ ok, fileName, formats[] }` shape the Android
     app already uses. Every format URL points back at this server's own
     download route — the app never receives raw googlevideo URLs (they are
     signed, IP-bound and short-lived).
   - `GET /api/youtube/download?id=<videoId>&format=<formatId>` — downloads
     the chosen format on the server (adaptive video+audio are merged into a
     real MP4 with ffmpeg; `format=yt-audio` returns M4A), then streams the
     finished file with an exact `Content-Length`. Format ids are a strict
     allowlist (`yt-best`, `yt-<height>p`, `yt-audio`); user input is never
     passed to yt-dlp as a format string. At most 3 downloads run at once.

   Extraction uses yt-dlp's `tv_embedded` player client first (full quality
   ladder, usually not bot-checked from datacenter IPs) and falls back to
   the `android` client. YouTube intermittently challenges server IPs with
   "sign in to confirm you're not a bot"; when that happens the API returns
   a clear Arabic error and retrying later usually works.

## Run locally

Requires Node ≥ 20, `yt-dlp` and `ffmpeg` on PATH (or run
`npm run setup:yt-dlp` to download yt-dlp into `server/bin/`, which the
server picks up automatically; `YT_DLP_PATH` overrides the location).

```bash
cd server
npm start
```

Health check: `GET /health` (also reports yt-dlp/ffmpeg availability).

Tests: `npm test` (URL validation, format allowlist, format-list building).

## Deploy on Render

Use the repository's `render.yaml` blueprint. The service now deploys as a
**Docker** web service (`server/Dockerfile`) because yt-dlp and ffmpeg must
be installed in the image — the previous plain-Node runtime had neither.

After deployment:

1. Copy the service's HTTPS URL (for the service name in `render.yaml` it
   is `https://oudi-downloader-api.onrender.com`).
2. Make sure it matches `YOUTUBE_SERVER_BASE_URL` in
   `app/src/main/java/com/oudi/downloader/YouTubeUrlPolicy.kt` — the app
   only accepts YouTube download links that point at that exact host.
3. Rebuild the Android app. Facebook/direct-media inspection keeps using
   the Cloudflare worker; only YouTube goes through this server.

Note: the free Render plan sleeps when idle, so the first YouTube inspect
after a while can take up to ~90 seconds (cold start + extraction). The app
already uses a 90-second timeout for YouTube inspection.

## Important

This API does not bypass DRM or log in to YouTube; private, age-restricted
and members-only videos fail with an explanatory error. Do not expose
arbitrary URL-fetching endpoints publicly without additional network-level
SSRF protections, authentication, rate limits, and abuse monitoring. The
YouTube endpoints only accept strictly validated YouTube video links/ids,
but they are still unauthenticated — anyone with the service URL can use
your bandwidth to download public videos, so keep an eye on usage.
