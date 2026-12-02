# OUDI Downloader API

The Node.js service inspects direct media-file URLs only when the source and
rights holder permit downloading.

## Endpoints

- `GET /health` — reports service health and supported capabilities.
- `GET /api/inspect?url=<direct-media-url>` — sends a bounded HEAD request
  and returns metadata only for direct audio/video media responses.

YouTube watch, Shorts, live, embed, and googlevideo URLs are not downloadable
file URLs. They are rejected with an explanatory Arabic message. The service
does not extract YouTube streams, invoke yt-dlp, or bypass DRM, sign-in,
access controls, or platform restrictions. Users should open YouTube links in
the official YouTube app/site and use only download options that YouTube itself
makes available.

## Run locally

Requires Node.js 20 or newer.

```bash
npm start
```

Run the policy tests:

```bash
npm test
```

## Deploy

The repository's `render.yaml` uses the lightweight Dockerfile in this
folder. The image contains only Node.js and this direct-media inspection API;
it does not install any media extractor or transcoder.

Direct links must still be authorized by the source and rights holder. A
successful HEAD inspection is not a guarantee that a later download will be
permitted or remain available.
