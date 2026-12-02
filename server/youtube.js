import { spawn, spawnSync } from "node:child_process";
import { createReadStream, existsSync } from "node:fs";
import { mkdtemp, readdir, rm, stat } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

// YouTube support for the OUDI Downloader API.
//
// Extraction runs on the server with yt-dlp (the Android app never sees raw
// googlevideo URLs: they are signed, IP-bound and short-lived, and the app's
// redirect guards reject them). The app only talks to this server:
//   GET /api/youtube/inspect?url=<youtube page url>
//       -> { ok, source: "youtube", fileName, title, thumbnail, formats }
//          where every format url points back at /api/youtube/download.
//   GET /api/youtube/download?id=<videoId>&format=<formatId>
//       -> streams an MP4 (adaptive video+audio merged by ffmpeg through
//          yt-dlp) or an M4A audio stream for format=yt-audio.

// Player clients are tried one at a time, in order, because listing several
// in a single yt-dlp call makes a hard failure from one client abort the
// whole extraction instead of falling back. The default web clients are
// stopped by YouTube's "sign in to confirm you're not a bot" check from
// datacenter IPs, so they are not used at all. tv_embedded exposes the full
// quality ladder (up to 4K) and is usually not challenged, but it fails for
// videos that disallow embedding. YouTube's bot check is per client AND
// per video — a video refused for one client/IP pair often passes with
// another client — so several fallbacks follow: android (may only offer a
// 360p muxed format without a PO token), then ios, tv and web_embedded,
// which hit different API surfaces with different check strictness.
const PLAYER_CLIENTS = ["tv_embedded", "android", "ios", "tv", "web_embedded"];

function playerClientArgs(client) {
  return ["--extractor-args", `youtube:player_client=${client}`];
}

// yt-dlp needs a JavaScript runtime to solve YouTube's player challenges;
// without one it warns that formats may be missing. This service itself runs
// on Node, so Node is always available to hand to yt-dlp.
const JS_RUNTIME_ARGS = ["--js-runtimes", "node"];

// Second-pass attempts: the same extraction but presenting a Chrome TLS
// fingerprint (yt-dlp impersonation). YouTube flags plain datacenter
// requests partly by TLS fingerprint, so these attempts succeed for some
// videos that every plain client fails on.
const IMPERSONATE_ARGS = ["--impersonate", "chrome"];
const IMPERSONATE_CLIENTS = ["web", "tv_embedded", "android"];

// Optional yt-dlp plugin directory (set in the Docker image): the bgutil
// PO-token provider plugin lives there. When set, yt-dlp automatically
// fetches proof-of-origin tokens from the local provider service, which is
// what lets flagged datacenter IPs pass YouTube's bot check for many videos.
const PLUGIN_ARGS = process.env.YTDLP_PLUGIN_DIR
  ? ["--plugin-dirs", process.env.YTDLP_PLUGIN_DIR]
  : [];

// The ordered extraction attempts: every plain client first, then the
// impersonated pass.
function extractionAttempts() {
  return [
    ...PLAYER_CLIENTS.map((client) => ({ client, extraArgs: [] })),
    ...IMPERSONATE_CLIENTS.map((client) => ({ client, extraArgs: IMPERSONATE_ARGS }))
  ];
}

const MAX_URL_LENGTH = 4096;
const VIDEO_ID_PATTERN = /^[A-Za-z0-9_-]{11}$/;
const INFO_TIMEOUT_MS = 45_000;
const DOWNLOAD_TIMEOUT_MS = 20 * 60_000;

const PAGE_HOSTS = new Set(["youtube.com", "youtu.be", "youtube-nocookie.com"]);

function isYouTubePageHost(host) {
  return PAGE_HOSTS.has(host) || [...PAGE_HOSTS].some((h) => host.endsWith(`.${h}`));
}

export function isYouTubeHost(rawHost) {
  const host = String(rawHost || "").toLowerCase().replace(/^\[|\]$/g, "").replace(/\.$/, "");
  return isYouTubePageHost(host);
}

// Strictly parse a YouTube page URL into a video id. Accepts watch pages,
// youtu.be short links, /shorts, /live, /embed and /v paths on youtube.com
// (including www/m/music subdomains) and youtube-nocookie.com embeds.
// Anything else (lookalike hosts, embedded credentials, playlists, channels)
// is rejected so this service never becomes an open proxy.
export function parseYouTubeVideoId(raw) {
  if (typeof raw !== "string" || raw.length === 0 || raw.length > MAX_URL_LENGTH) {
    throw new Error("رابط YouTube غير صالح أو أطول من المسموح");
  }
  let url;
  try {
    url = new URL(raw);
  } catch {
    throw new Error("رابط YouTube غير صالح");
  }
  if (!["http:", "https:"].includes(url.protocol)) {
    throw new Error("يسمح بروابط HTTP وHTTPS فقط");
  }
  if (url.username || url.password) {
    throw new Error("الرابط يحتوي على بيانات دخول مضمّنة؛ أزلها وحاول مجددًا");
  }
  const host = url.hostname.toLowerCase().replace(/\.$/, "");
  if (!isYouTubePageHost(host)) {
    throw new Error("هذا الرابط ليس من YouTube");
  }

  let id = null;
  if (host === "youtu.be" || host.endsWith(".youtu.be")) {
    id = url.pathname.split("/").filter(Boolean)[0] || null;
  } else if (url.pathname === "/watch") {
    id = url.searchParams.get("v");
  } else {
    const match = url.pathname.match(/^\/(?:shorts|live|embed|v)\/([^/?#]+)/);
    if (match) id = match[1];
  }
  if (!id || !VIDEO_ID_PATTERN.test(id)) {
    throw new Error("تعذر العثور على معرّف فيديو صالح في رابط YouTube؛ الصق رابط فيديو أو Shorts");
  }
  return { id, canonicalUrl: `https://www.youtube.com/watch?v=${id}` };
}

export function sanitizeFileBaseName(title) {
  const cleaned = String(title || "")
    .replace(/[\u0000-\u001f\u007f]/g, " ")
    .split("")
    .map((ch) => (":*?\"<>|/\\".includes(ch) ? "_" : ch))
    .join("")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 120);
  return cleaned || "youtube-video";
}

// Maps the public format ids handed to the app onto yt-dlp format selectors.
// User input is never passed to yt-dlp as a format string.
export function resolveFormatSelector(formatId, { ffmpegAvailable }) {
  if (formatId === "yt-audio") return "ba[ext=m4a]/ba";
  if (formatId === "yt-best") {
    return ffmpegAvailable ? "bv*+ba[ext=m4a]/bv*+ba/b" : "b[ext=mp4]/b";
  }
  const match = /^yt-(\d{3,4})p$/.exec(String(formatId || ""));
  if (!match) return null;
  const height = match[1];
  return ffmpegAvailable
    ? `bv*[height=${height}]+ba[ext=m4a]/bv*[height=${height}]+ba/b[height=${height}]/bv*+ba/b`
    : `b[height=${height}][ext=mp4]/b[height=${height}]/b`;
}

export function isValidFormatId(formatId) {
  return formatId === "yt-audio" || formatId === "yt-best" || /^yt-\d{3,4}p$/.test(String(formatId || ""));
}

// Builds the app-compatible format list from yt-dlp's -J output.
export function buildYouTubeFormats(info, { serverBaseUrl, ffmpegAvailable }) {
  const videoId = info?.id;
  const formats = Array.isArray(info?.formats) ? info.formats : [];
  const heights = new Set();
  const muxedHeights = new Set();
  for (const f of formats) {
    if (!f || !f.height || !f.vcodec || f.vcodec === "none") continue;
    heights.add(f.height);
    if (f.acodec && f.acodec !== "none") muxedHeights.add(f.height);
  }
  const usableHeights = (ffmpegAvailable ? [...heights] : [...muxedHeights])
    .sort((a, b) => b - a)
    .slice(0, 8);

  const downloadUrl = (formatId) =>
    `${serverBaseUrl}/api/youtube/download?id=${encodeURIComponent(videoId)}&format=${formatId}`;

  const result = [];
  if (ffmpegAvailable && usableHeights.length > 0) {
    result.push({
      id: "yt-best",
      label: "أفضل جودة • MP4",
      mimeType: "video/mp4",
      size: null,
      url: downloadUrl("yt-best")
    });
  }
  for (const height of usableHeights) {
    result.push({
      id: `yt-${height}p`,
      label: `جودة ${height}p • MP4`,
      mimeType: "video/mp4",
      size: null,
      url: downloadUrl(`yt-${height}p`)
    });
  }
  const hasAudio = formats.some((f) => f && f.acodec && f.acodec !== "none" && (!f.vcodec || f.vcodec === "none"));
  if (hasAudio) {
    result.push({
      id: "yt-audio",
      label: "صوت فقط • M4A",
      mimeType: "audio/mp4",
      size: null,
      url: downloadUrl("yt-audio")
    });
  }
  return result;
}

export function resolveYtDlpPath() {
  if (process.env.YT_DLP_PATH) return process.env.YT_DLP_PATH;
  const localBin = join(dirname(fileURLToPath(import.meta.url)), "bin", "yt-dlp");
  if (existsSync(localBin)) return localBin;
  return "yt-dlp";
}

export function detectTools() {
  const ytDlpPath = resolveYtDlpPath();
  const ytDlp = spawnSync(ytDlpPath, ["--version"], { encoding: "utf8", timeout: 10_000 });
  const ffmpeg = spawnSync("ffmpeg", ["-version"], { encoding: "utf8", timeout: 10_000 });
  return {
    ytDlpPath,
    ytDlpAvailable: ytDlp.status === 0,
    ytDlpVersion: ytDlp.status === 0 ? String(ytDlp.stdout).trim().split("\n")[0] : null,
    ffmpegAvailable: ffmpeg.status === 0
  };
}

// Runs yt-dlp with each player client in turn (args must end with the video
// URL; the client args are inserted before it). Rejects with the last
// client's error if every client fails.
async function runYtDlp(args, { timeoutMs }) {
  let lastError = null;
  for (const { client, extraArgs } of extractionAttempts()) {
    try {
      return await runYtDlpOnce(
        [...args.slice(0, -1), ...extraArgs, ...playerClientArgs(client), args[args.length - 1]],
        { timeoutMs }
      );
    } catch (error) {
      lastError = error;
    }
  }
  throw lastError || new Error("تعذر استخراج الفيديو من YouTube");
}

function runYtDlpOnce(args, { timeoutMs }) {
  return new Promise((resolve, reject) => {
    const child = spawn(resolveYtDlpPath(), [...PLUGIN_ARGS, ...args], { stdio: ["ignore", "pipe", "pipe"] });
    let stdout = "";
    let stderr = "";
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      reject(new Error("انتهت مهلة الاتصال بـ YouTube؛ حاول مجددًا"));
    }, timeoutMs);
    child.stdout.on("data", (chunk) => {
      stdout += chunk;
      if (stdout.length > 16 * 1024 * 1024) child.kill("SIGKILL");
    });
    child.stderr.on("data", (chunk) => {
      stderr = (stderr + chunk).slice(-4096);
    });
    child.on("error", (error) => {
      clearTimeout(timer);
      reject(new Error(
        error.code === "ENOENT"
          ? "أداة yt-dlp غير مثبتة على الخادم؛ راجع تعليمات النشر في server/README.md"
          : `تعذر تشغيل yt-dlp: ${error.message}`
      ));
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (code === 0) return resolve(stdout);
      reject(new Error(youTubeErrorFromStderr(stderr)));
    });
  });
}

function youTubeErrorFromStderr(stderr) {
  const text = String(stderr || "");
  if (/sign in to confirm|not a bot/i.test(text)) {
    return "رفض YouTube الطلب من عنوان الخادم؛ حاول مجددًا لاحقًا أو من خادم آخر";
  }
  if (/private video|video is private/i.test(text)) return "هذا الفيديو خاص ولا يمكن تنزيله";
  if (/video unavailable|removed|deleted/i.test(text)) return "هذا الفيديو غير متاح على YouTube";
  if (/age-restricted|sign in to confirm your age/i.test(text)) return "هذا الفيديو مقيّد بالعمر ولا يمكن تنزيله بدون تسجيل دخول";
  if (/members-only|join this channel/i.test(text)) return "هذا الفيديو متاح لأعضاء القناة فقط";
  return "تعذر استخراج الفيديو من YouTube؛ تأكد أن الرابط صحيح والفيديو عام";
}

export async function inspectYouTube(rawUrl, { serverBaseUrl, tools }) {
  const { id, canonicalUrl } = parseYouTubeVideoId(rawUrl);
  if (!tools.ytDlpAvailable) {
    throw new Error("أداة yt-dlp غير مثبتة على الخادم؛ راجع تعليمات النشر في server/README.md");
  }
  const raw = await runYtDlp(
    ["-J", "--no-playlist", "--no-warnings", "--socket-timeout", "15", ...JS_RUNTIME_ARGS, canonicalUrl],
    { timeoutMs: INFO_TIMEOUT_MS }
  );
  let info;
  try {
    info = JSON.parse(raw);
  } catch {
    throw new Error("تعذر قراءة بيانات الفيديو من YouTube");
  }
  const formats = buildYouTubeFormats(info, { serverBaseUrl, ffmpegAvailable: tools.ffmpegAvailable });
  if (formats.length === 0) {
    return { ok: false, error: "لم يعثر الخادم على صيغة تنزيل متاحة لهذا الفيديو" };
  }
  const title = info.title || "youtube-video";
  return {
    ok: true,
    source: "youtube",
    contentType: "video/mp4",
    fileName: `${sanitizeFileBaseName(title)}.mp4`,
    title,
    thumbnail: typeof info.thumbnail === "string" ? info.thumbnail : null,
    duration: Number.isFinite(info.duration) ? info.duration : null,
    merged: tools.ffmpegAvailable,
    formats
  };
}

function downloadWithClient({ videoId, formatId, tools, workDir, client, extraArgs = [], timeoutMs }) {
  return new Promise((resolve, reject) => {
    const selector = resolveFormatSelector(formatId, { ffmpegAvailable: tools.ffmpegAvailable });
    const isAudio = formatId === "yt-audio";
    const args = [
      ...PLUGIN_ARGS,
      "-f", selector,
      "--no-playlist",
      "--no-warnings",
      "--socket-timeout", "15",
      "--retries", "3",
      "-S", "res,vcodec:h264",
      ...JS_RUNTIME_ARGS,
      ...extraArgs,
      ...playerClientArgs(client),
      "-o", join(workDir, "%(id)s.%(ext)s")
    ];
    if (!isAudio && tools.ffmpegAvailable) args.push("--merge-output-format", "mp4");
    args.push(`https://www.youtube.com/watch?v=${videoId}`);

    const child = spawn(resolveYtDlpPath(), args, { stdio: ["ignore", "ignore", "pipe"] });
    let stderr = "";
    const timer = setTimeout(() => child.kill("SIGKILL"), timeoutMs);
    child.stderr.on("data", (chunk) => {
      stderr = (stderr + chunk).slice(-4096);
    });
    child.on("error", (error) => {
      clearTimeout(timer);
      reject(new Error(`تعذر تشغيل yt-dlp: ${error.message}`));
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (code === 0) return resolve();
      reject(new Error(youTubeErrorFromStderr(stderr)));
    });
  });
}

// Downloads a YouTube format with yt-dlp into a server temp file, then
// streams the finished file to the HTTP response. A temp file is used
// (instead of piping yt-dlp's stdout) because an MP4 muxer cannot write a
// regular, seekable MP4 to a pipe: piped merges silently come out as
// MPEG-TS despite the .mp4 name. The temp file also gives the app an exact
// Content-Length for its progress display. The file is deleted as soon as
// the response ends or the client disconnects.
export async function streamYouTubeDownload(req, res, { videoId, formatId, tools }) {
  const workDir = await mkdtemp(join(tmpdir(), "oudi-yt-"));
  const cleanup = () => rm(workDir, { recursive: true, force: true }).catch(() => {});
  try {
    let lastError = null;
    let downloaded = false;
    for (const { client, extraArgs } of extractionAttempts()) {
      try {
        await downloadWithClient({
          videoId, formatId, tools, workDir, client, extraArgs, timeoutMs: DOWNLOAD_TIMEOUT_MS
        });
        downloaded = true;
        break;
      } catch (error) {
        lastError = error;
      }
    }
    if (!downloaded) {
      res.writeHead(422, { "content-type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ ok: false, error: lastError?.message || "تعذر تنزيل الفيديو من YouTube" }));
      return;
    }
    const files = (await readdir(workDir)).filter((name) => !name.endsWith(".part"));
    if (files.length === 0) throw new Error("تعذر إنشاء ملف التنزيل على الخادم");
    const filePath = join(workDir, files[0]);
    const { size } = await stat(filePath);
    const ext = files[0].split(".").pop()?.toLowerCase() || "mp4";
    const contentType = formatId === "yt-audio"
      ? (ext === "mp4" || ext === "m4a" ? "audio/mp4" : "audio/*")
      : (ext === "webm" ? "video/webm" : "video/mp4");
    res.writeHead(200, {
      "content-type": contentType,
      "content-length": size,
      "content-disposition": `attachment; filename="youtube-${videoId}.${ext}"`,
      "cache-control": "no-store",
      "access-control-allow-origin": "*"
    });
    await new Promise((resolve) => {
      const stream = createReadStream(filePath);
      stream.on("error", () => { res.destroy(); resolve(); });
      res.on("close", resolve);
      res.on("finish", resolve);
      stream.pipe(res);
    });
  } catch (error) {
    if (!res.headersSent) {
      res.writeHead(500, { "content-type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ ok: false, error: error.message || "تعذر تنزيل الفيديو" }));
    } else if (!res.writableEnded) {
      res.destroy();
    }
  } finally {
    await cleanup();
  }
}
