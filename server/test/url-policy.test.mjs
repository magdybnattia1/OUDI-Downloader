import test from "node:test";
import assert from "node:assert/strict";
import { isYouTubeHost, validateMediaUrl } from "../url-policy.js";

test("recognizes YouTube and media CDN hosts including subdomains", () => {
  for (const host of [
    "youtube.com", "www.youtube.com", "music.youtube.com", "youtu.be",
    "youtube-nocookie.com", "www.youtube-nocookie.com", "googlevideo.com",
    "rr1---sn-example.googlevideo.com", "youtube.com."
  ]) assert.equal(isYouTubeHost(host), true, host);
});

test("does not block lookalike host names", () => {
  for (const host of ["youtube.com.evil.example","notyoutube.com","youtu.be.evil.example","example.com"])
    assert.equal(isYouTubeHost(host), false, host);
});

test("rejects YouTube watch pages and media CDN URLs as non-downloadable", () => {
  for (const url of [
    "https://www.youtube.com/watch?v=abcdefghijk",
    "https://youtu.be/abcdefghijk",
    "https://youtube.com/shorts/abcdefghijk",
    "https://music.youtube.com/watch?v=abcdefghijk",
    "https://rr1---sn-example.googlevideo.com/videoplayback"
  ]) assert.throws(() => validateMediaUrl(url), /روابط مشاهدة YouTube ليست روابط ملفات قابلة للتنزيل/, url);
});

test("accepts ordinary direct HTTP and HTTPS URLs", () => {
  assert.equal(validateMediaUrl("https://cdn.example/video.mp4").href, "https://cdn.example/video.mp4");
  assert.equal(validateMediaUrl("http://downloads.example/audio.mp3").href, "http://downloads.example/audio.mp3");
});

test("rejects unsafe schemes, local hosts, and malformed URLs", () => {
  for (const url of [
    "ftp://cdn.example/video.mp4","file:///sdcard/video.mp4","http://localhost/video.mp4",
    "http://127.0.0.1/video.mp4","http://10.0.0.1/video.mp4","not a url",""
  ]) assert.throws(() => validateMediaUrl(url), Error, url);
});
