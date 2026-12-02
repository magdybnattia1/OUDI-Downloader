# OUDI Downloader API with YouTube support.
# yt-dlp + ffmpeg are required at runtime: yt-dlp extracts YouTube formats
# and ffmpeg merges adaptive video+audio streams into a single MP4.
# The standalone yt-dlp binary is picked by CPU architecture at build time
# (SnapDeploy builds on ARM64, other hosts on x86_64) and bundles its own
# Python, so no python3 install is needed. `yt-dlp --version` runs during
# the build so a wrong binary fails the build loudly instead of failing
# the first real download.
#
# The image also bundles the bgutil PO-token provider (pot-server/) and its
# yt-dlp plugin (pot-plugin/): YouTube demands proof-of-origin tokens from
# flagged datacenter IPs, and the provider mints them locally so extraction
# succeeds for videos that plain requests get refused for. The provider
# listens on 127.0.0.1:4416 inside the container only.
FROM node:22-slim

RUN apt-get update \
  && apt-get install -y --no-install-recommends ffmpeg curl ca-certificates \
  && ARCH="$(uname -m)" \
  && case "$ARCH" in \
       aarch64|arm64) YTDLP_ASSET="yt-dlp_linux_aarch64" ;; \
       *) YTDLP_ASSET="yt-dlp_linux" ;; \
     esac \
  && curl -L "https://github.com/yt-dlp/yt-dlp/releases/latest/download/${YTDLP_ASSET}" \
       -o /usr/local/bin/yt-dlp \
  && chmod a+rx /usr/local/bin/yt-dlp \
  && /usr/local/bin/yt-dlp --version \
  && apt-get purge -y curl \
  && apt-get autoremove -y \
  && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY package.json ./
COPY server.js youtube.js ./
COPY pot-plugin/ ./pot-plugin/
COPY pot-server/ ./pot-server/
RUN cd pot-server \
  && npm ci --no-audit --no-fund \
  && npx tsc \
  && npm prune --omit=dev --no-audit --no-fund

ENV NODE_ENV=production
ENV YTDLP_PLUGIN_DIR=/app/pot-plugin
EXPOSE 3000
CMD ["sh", "-c", "node pot-server/build/main.js --host 127.0.0.1 & exec node server.js"]
