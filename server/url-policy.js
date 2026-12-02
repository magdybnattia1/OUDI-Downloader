const MAX_URL_LENGTH = 4096;
const BLOCKED_HOSTS = new Set(["localhost", "127.0.0.1", "::1", "0.0.0.0"]);
const YOUTUBE_HOSTS = ["youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com"];

export function isYouTubeHost(rawHost) {
  const host = String(rawHost || "")
    .toLowerCase()
    .replace(/^\[|\]$/g, "")
    .replace(/\.+$/, "");
  return YOUTUBE_HOSTS.some((domain) => host === domain || host.endsWith(`.${domain}`));
}

export function validateMediaUrl(raw) {
  if (typeof raw !== "string" || raw.length === 0 || raw.length > MAX_URL_LENGTH) {
    throw new Error("رابط غير صالح أو أطول من المسموح");
  }
  let url;
  try {
    url = new URL(raw);
  } catch {
    throw new Error("رابط غير صالح");
  }
  if (!["http:", "https:"].includes(url.protocol)) {
    throw new Error("يسمح بروابط HTTP وHTTPS فقط");
  }
  if (isYouTubeHost(url.hostname)) {
    throw new Error("روابط مشاهدة YouTube ليست روابط ملفات قابلة للتنزيل. استخدم خيارات YouTube الرسمية التي تتيحها المنصة.");
  }
  const host = url.hostname.toLowerCase().replace(/^\[|\]$/g, "");
  if (BLOCKED_HOSTS.has(host) || host.endsWith(".localhost") || host.endsWith(".local") ||
      host.endsWith(".internal") || /^\d{1,3}(\.\d{1,3}){3}$/.test(host) || host.includes(":")) {
    throw new Error("هذا المضيف غير مسموح");
  }
  url.hash = "";
  return url;
}
