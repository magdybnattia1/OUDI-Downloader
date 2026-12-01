import test from "node:test";
import assert from "node:assert/strict";
import {
  buildYouTubeFormats,
  isValidFormatId,
  isYouTubeHost,
  parseYouTubeVideoId,
  resolveFormatSelector,
  sanitizeFileBaseName
} from "../youtube.js";

const ID = "jNQXAC9IVRw"; // "Me at the zoo", 11-char id

test("accepts watch, short, shorts, live, embed and music links", () => {
  const accepted = [
    `https://www.youtube.com/watch?v=${ID}`,
    `https://youtube.com/watch?v=${ID}&t=42s`,
    `https://m.youtube.com/watch?v=${ID}`,
    `https://music.youtube.com/watch?v=${ID}`,
    `https://youtu.be/${ID}`,
    `https://youtu.be/${ID}?si=share`,
    `https://www.youtube.com/shorts/${ID}`,
    `https://www.youtube.com/shorts/${ID}?feature=share`,
    `https://www.youtube.com/live/${ID}`,
    `https://www.youtube.com/embed/${ID}`,
    `https://www.youtube-nocookie.com/embed/${ID}`
  ];
  for (const url of accepted) {
    const parsed = parseYouTubeVideoId(url);
    assert.equal(parsed.id, ID, url);
    assert.equal(parsed.canonicalUrl, `https://www.youtube.com/watch?v=${ID}`, url);
  }
});

test("rejects lookalike hosts, credentials, and non-video pages", () => {
  const rejected = [
    `https://youtube.com.evil.example/watch?v=${ID}`,
    `https://notyoutube.com/watch?v=${ID}`,
    `https://example.com/watch?v=${ID}`,
    `https://user:password@www.youtube.com/watch?v=${ID}`,
    "https://www.youtube.com/feed/subscriptions",
    "https://www.youtube.com/playlist?list=PL123",
    "https://www.youtube.com/watch",
    "https://www.youtube.com/watch?v=tooshort",
    "https://youtu.be/",
    `ftp://www.youtube.com/watch?v=${ID}`,
    "not a url",
    ""
  ];
  for (const url of rejected) {
    assert.throws(() => parseYouTubeVideoId(url), url);
  }
});

test("isYouTubeHost matches real hosts only", () => {
  assert.equal(isYouTubeHost("www.youtube.com"), true);
  assert.equal(isYouTubeHost("music.youtube.com"), true);
  assert.equal(isYouTubeHost("youtu.be"), true);
  assert.equal(isYouTubeHost("youtube.com.evil.example"), false);
  assert.equal(isYouTubeHost("googlevideo.com"), false);
  assert.equal(isYouTubeHost(""), false);
});

test("format ids are a strict allowlist and selectors never come from input", () => {
  assert.equal(isValidFormatId("yt-best"), true);
  assert.equal(isValidFormatId("yt-audio"), true);
  assert.equal(isValidFormatId("yt-720p"), true);
  assert.equal(isValidFormatId("best; rm -rf /"), false);
  assert.equal(isValidFormatId("18"), false);
  assert.equal(resolveFormatSelector("yt-720p", { ffmpegAvailable: true }), "bv*[height=720]+ba[ext=m4a]/bv*[height=720]+ba/b[height=720]/bv*+ba/b");
  assert.equal(resolveFormatSelector("yt-720p", { ffmpegAvailable: false }), "b[height=720][ext=mp4]/b[height=720]/b");
  assert.equal(resolveFormatSelector("evil", { ffmpegAvailable: true }), null);
});

const fakeInfo = {
  id: ID,
  title: "Some: Video? <Title>",
  formats: [
    { format_id: "399", height: 1080, vcodec: "av01", acodec: "none" },
    { format_id: "248", height: 1080, vcodec: "vp9", acodec: "none" },
    { format_id: "137", height: 1080, vcodec: "avc1", acodec: "none" },
    { format_id: "136", height: 720, vcodec: "avc1", acodec: "none" },
    { format_id: "18", height: 360, vcodec: "avc1", acodec: "mp4a" },
    { format_id: "140", height: null, vcodec: "none", acodec: "mp4a" }
  ]
};

test("builds merged format list pointing at the server download route", () => {
  const formats = buildYouTubeFormats(fakeInfo, {
    serverBaseUrl: "https://api.example",
    ffmpegAvailable: true
  });
  assert.deepEqual(
    formats.map((f) => f.id),
    ["yt-best", "yt-1080p", "yt-720p", "yt-360p", "yt-audio"]
  );
  for (const f of formats) {
    assert.ok(f.url.startsWith(`https://api.example/api/youtube/download?id=${ID}&format=`), f.url);
    assert.ok(!f.url.includes("googlevideo"), f.url);
  }
});

test("without ffmpeg only muxed heights are offered", () => {
  const formats = buildYouTubeFormats(fakeInfo, {
    serverBaseUrl: "https://api.example",
    ffmpegAvailable: false
  });
  assert.deepEqual(formats.map((f) => f.id), ["yt-360p", "yt-audio"]);
});

test("sanitizes titles for file names", () => {
  assert.equal(sanitizeFileBaseName('a/b: c? "d"'), "a_b_ c_ _d_");
  assert.equal(sanitizeFileBaseName(""), "youtube-video");
  assert.equal(sanitizeFileBaseName("x".repeat(200)).length, 120);
});
