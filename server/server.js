import http from "node:http";
import { URL } from "node:url";
import { validateMediaUrl } from "./url-policy.js";

const PORT = Number(process.env.PORT || 3000);
const MAX_URL_LENGTH = 4096;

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

async function handleGenericInspect(res, requestUrl) {
  try {
    const raw = requestUrl.searchParams.get("url");
    if (typeof raw !== "string" || raw.length > MAX_URL_LENGTH) {
      throw new Error("رابط غير صالح أو أطول من المسموح");
    }
    const result = await inspect(validateMediaUrl(raw));
    return json(res, result.ok ? 200 : 422, result);
  } catch (error) {
    const message = error.name === "AbortError"
      ? "انتهت مهلة الاتصال بالمصدر"
      : (error.message || "تعذر فحص الرابط");
    return json(res, 400, { ok: false, error: message });
  }
}

const server = http.createServer(async (req, res) => {
  if (req.method === "OPTIONS") return json(res, 204, {});
  let requestUrl;
  try {
    requestUrl = new URL(req.url, `http://${req.headers.host || "localhost"}`);
  } catch {
    return json(res, 400, { ok: false, error: "طلب غير صالح" });
  }
  const pathname = requestUrl.pathname;

  if (req.method === "GET" && pathname === "/health") {
    return json(res, 200, {
      ok: true,
      service: "OUDI Downloader API",
      capabilities: { directMediaInspection: true, youtubeDownloads: false }
    });
  }

  if (pathname === "/api/youtube/inspect" || pathname === "/api/youtube/download") {
    return json(res, 410, {
      ok: false,
      error: "روابط مشاهدة YouTube ليست روابط ملفات قابلة للتنزيل. استخدم خيارات YouTube الرسمية التي تتيحها المنصة."
    });
  }

  if (req.method !== "GET" || pathname !== "/api/inspect") {
    return json(res, 404, { ok: false, error: "Not found" });
  }
  return handleGenericInspect(res, requestUrl);
});

server.listen(PORT, "0.0.0.0", () => {
  console.log(`OUDI Downloader direct-media API listening on ${PORT}`);
});
