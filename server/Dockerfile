# OUDI Downloader API with YouTube support.
# yt-dlp + ffmpeg are required at runtime: yt-dlp extracts YouTube formats
# and ffmpeg merges adaptive video+audio streams into a single MP4.
FROM node:20-slim

RUN apt-get update \
  && apt-get install -y --no-install-recommends ffmpeg curl ca-certificates \
  && curl -L https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp \
       -o /usr/local/bin/yt-dlp \
  && chmod a+rx /usr/local/bin/yt-dlp \
  && apt-get purge -y curl \
  && apt-get autoremove -y \
  && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY package.json ./
COPY server.js youtube.js ./

ENV NODE_ENV=production
EXPOSE 3000
CMD ["node", "server.js"]
