# OUDI Downloader API with YouTube support.
# yt-dlp + ffmpeg are required at runtime: yt-dlp extracts YouTube formats
# and ffmpeg merges adaptive video+audio streams into a single MP4.
# The standalone yt-dlp binary is picked by CPU architecture at build time
# (SnapDeploy builds on ARM64, other hosts on x86_64) and bundles its own
# Python, so no python3 install is needed. `yt-dlp --version` runs during
# the build so a wrong binary fails the build loudly instead of failing
# the first real download.
FROM node:20-slim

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

ENV NODE_ENV=production
EXPOSE 3000
CMD ["node", "server.js"]
