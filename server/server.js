import http from "node:http";
import { URL } from "node:url";
import {
  detectTools,
  inspectYouTube,
  isValidFormatId,
  isYouTubeHost,
  parseYouTubeVideoId,
  streamYouTubeDownload
} from "./youtube.js";

const PORT = Number(process.env.PORT || 3000);
const MAX_URL_LENGTH = 4096;
const BLOCKED_HOSTS = new Set(["localhost", "127.0.0.1", "::1", "0.0.0.0"]);
const MAX_CONCURRENT_YOUTUBE_DOWNLOADS = 3;

let cachedTools = null;
function tools() {
  if (!cachedTools) cachedTools = detectTools();
  return cachedTools;
}

let activeYouTubeDownloads = 0;

function serverBaseUrl(req) {
  const host = String(req.headers.host || `localhost:${PORT}`).trim();
  const forwarded = String(req.headers["x-forwarded-proto"] || "").split(",")[0].trim();
  // Public hosts are always reached over HTTPS (the host's proxy terminates
  // TLS), but the proxy-to-container hop is http and some proxies report
  // THAT as x-forwarded-proto — trusting it hands the app cleartext
  // download URLs that Android blocks. So: public host => always https;
  // only local development uses the forwarded proto or plain http.
  const isLocal = /^(localhost|127\.|0\.0\.0\.0|\[::1\])/.test(host);
  const proto = isLocal ? (forwarded || "http") : "https";
  return `${proto}://${host}`;
}

function json(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "content-length": Buffer.byteLength(data),
    "cache-control": "no-store",
    "access-control-allow-origin": "*",
    "access-control-allow-methods": "GET, OPTIONS",
    "access-control-allow-headers": "content-type"
  });
  res.end(data);
}

function validateMediaUrl(raw) {
  if (typeof raw !== "string" || raw.length > MAX_URL_LENGTH) {
    throw new Error("رابط غير صالح أو أطول من المسموح");
  }
  const url = new URL(raw);
  if (!["http:", "https:"].includes(url.protocol)) throw new Error("يسمح بروابط HTTP وHTTPS فقط");
  const host = url.hostname.toLowerCase().replace(/^\[|\]$/g, "");
  if (BLOCKED_HOSTS.has(host) || host.endsWith(".localhost") || host.endsWith(".local") ||
      host.endsWith(".internal") || /^\d{1,3}(\.\d{1,3}){3}$/.test(host) || host.includes(":")) {
    throw new Error("هذا المضيف غير مسموح");
  }
  url.hash = "";
  return url;
}

async function inspect(url) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 9000);
  try {
    const response = await fetch(url, {
      method: "HEAD",
      redirect: "manual",
      signal: controller.signal,
      headers: { "user-agent": "OUDI-Downloader/1.0" }
    });
    if (response.status >= 300 && response.status < 400) {
      return { ok: false, error: "الرابط يحوّل إلى عنوان آخر؛ استخدم رابط الملف النهائي المباشر" };
    }
    if (!response.ok) return { ok: false, error: `المصدر ردّ بالحالة ${response.status}` };

    const type = (response.headers.get("content-type") || "").split(";")[0].trim().toLowerCase();
    const length = Number(response.headers.get("content-length") || 0);
    const disposition = response.headers.get("content-disposition") || "";
    const isMedia = type.startsWith("video/") || type.startsWith("audio/") ||
      type === "application/octet-stream" || type === "application/vnd.apple.mpegurl" ||
      type === "application/x-mpegurl";
    if (!isMedia) {
      return { ok: false, error: "الرابط لا يشير إلى ملف وسائط مباشر", contentType: type || "unknown" };
    }
    return {
      ok: true,
      source: "direct",
      contentType: type,
      size: Number.isFinite(length) && length > 0 ? length : null,
      fileName: disposition.match(/filename\*?=(?:UTF-8''|")?([^";]+)/i)?.[1]?.replace(/"/g, "") || null,
      formats: [{ id: "original", label: "الصيغة الأصلية", mimeType: type, size: length || null, url: url.toString() }]
    };
  } finally {
    clearTimeout(timeout);
  }
}

async function handleYouTubeInspect(req, res, requestUrl) {
  try {
    const result = await inspectYouTube(requestUrl.searchParams.get("url"), {
      serverBaseUrl: serverBaseUrl(req),
      tools: tools()
    });
    return json(res, result.ok ? 200 : 422, result);
  } catch (error) {
    return json(res, 400, { ok: false, error: error.message || "تعذر فحص رابط YouTube" });
  }
}

async function handleYouTubeDownload(req, res, requestUrl) {
  const id = requestUrl.searchParams.get("id") || "";
  const format = requestUrl.searchParams.get("format") || "";
  if (!/^[A-Za-z0-9_-]{11}$/.test(id)) {
    return json(res, 400, { ok: false, error: "معرّف فيديو YouTube غير صالح" });
  }
  if (!isValidFormatId(format)) {
    return json(res, 400, { ok: false, error: "صيغة تنزيل YouTube غير صالحة؛ افحص الرابط من جديد واختر من القائمة" });
  }
  if (!tools().ytDlpAvailable) {
    return json(res, 500, { ok: false, error: "أداة yt-dlp غير مثبتة على الخادم؛ راجع تعليمات النشر في server/README.md" });
  }
  if (activeYouTubeDownloads >= MAX_CONCURRENT_YOUTUBE_DOWNLOADS) {
    return json(res, 429, { ok: false, error: "الخادم مشغول بتنزيلات أخرى الآن؛ حاول مجددًا بعد قليل" });
  }
  activeYouTubeDownloads += 1;
  try {
    await streamYouTubeDownload(req, res, { videoId: id, formatId: format, tools: tools() });
  } finally {
    activeYouTubeDownloads -= 1;
  }
}

const server = http.createServer(async (req, res) => {
  if (req.method === "OPTIONS") return json(res, 204, {});
  const requestUrl = new URL(req.url, `http://${req.headers.host || "localhost"}`);
  const pathname = requestUrl.pathname;
  if (req.method === "GET" && pathname === "/health") {
    const t = tools();
    return json(res, 200, {
      ok: true,
      service: "OUDI Downloader API",
      youtube: { ytDlp: t.ytDlpAvailable, ytDlpVersion: t.ytDlpVersion, ffmpeg: t.ffmpegAvailable }
    });
  }
  if (req.method === "GET" && pathname === "/api/youtube/download") {
    return handleYouTubeDownload(req, res, requestUrl);
  }
  if (req.method !== "GET" || (pathname !== "/api/inspect" && pathname !== "/api/youtube/inspect")) {
    return json(res, 404, { ok: false, error: "Not found" });
  }
  // YouTube page links are handled by the yt-dlp based extractor, never by
  // the direct-media probe below.
  const rawTarget = requestUrl.searchParams.get("url");
  const rawHost = (() => {
    try {
      return rawTarget ? new URL(rawTarget).hostname : "";
    } catch {
      return "";
    }
  })();
  if (pathname === "/api/youtube/inspect" || (rawTarget && isYouTubeHost(rawHost))) {
    if (pathname === "/api/inspect" && rawTarget) {
      try {
        parseYouTubeVideoId(rawTarget);
      } catch {
        // Not actually a YouTube link (lookalike host etc.): fall through to
        // the generic validation, which rejects it on its own merits.
        return handleGenericInspect(req, res, requestUrl);
      }
    }
    return handleYouTubeInspect(req, res, requestUrl);
  }
  return handleGenericInspect(req, res, requestUrl);
});

async function handleGenericInspect(req, res, requestUrl) {
  try {
    const mediaUrl = validateMediaUrl(requestUrl.searchParams.get("url"));
    const result = await inspect(mediaUrl);
    return json(res, result.ok ? 200 : 422, result);
  } catch (error) {
    const message = error.name === "AbortError" ? "انتهت مهلة الاتصال بالمصدر" : (error.message || "تعذر فحص الرابط");
    return json(res, 400, { ok: false, error: message });
  }
}

server.listen(PORT, "0.0.0.0", () => {
  console.log(`OUDI Downloader API listening on ${PORT}`);
});
