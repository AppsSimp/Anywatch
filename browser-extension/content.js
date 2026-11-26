(() => {
  /**
   * Find the primary video element on the page.
   * Prioritizes actively playing videos with readyState > 0, then largest bounding rect area.
   * @returns {HTMLVideoElement | null}
   */
  function findActiveVideo() {
    const videos = Array.from(document.querySelectorAll("video"));
    if (videos.length === 0) {
      return null;
    }

    const playing = videos.filter((v) => !v.paused && v.readyState > 0);
    const candidates = playing.length > 0 ? playing : videos;

    let bestVideo = candidates[0];
    let bestArea = -1;

    for (const video of candidates) {
      const rect = video.getBoundingClientRect();
      const area = Math.max(0, rect.width) * Math.max(0, rect.height);
      if (area > bestArea) {
        bestArea = area;
        bestVideo = video;
      }
    }

    return bestVideo;
  }

  /**
   * Extract YouTube video ID from standard watch, shorts, live, embed, or youtu.be URLs.
   * @param {string} rawUrl
   * @param {string} domain
   * @returns {string | null}
   */
  function extractYouTubeVideoId(rawUrl, domain) {
    const isYouTube =
      domain === "youtube.com" ||
      domain === "m.youtube.com" ||
      domain === "youtu.be" ||
      domain.endsWith(".youtube.com");

    if (!isYouTube) {
      return null;
    }

    try {
      const parsed = new URL(rawUrl);

      if (domain === "youtu.be") {
        const segment = parsed.pathname.split("/").filter(Boolean)[0];
        return segment || null;
      }

      const vParam = parsed.searchParams.get("v");
      if (vParam) {
        return vParam;
      }

      const parts = parsed.pathname.split("/").filter(Boolean);
      const markers = ["shorts", "live", "embed"];
      for (const marker of markers) {
        const idx = parts.indexOf(marker);
        if (idx !== -1 && parts[idx + 1]) {
          return parts[idx + 1];
        }
      }
    } catch (_) {
      return null;
    }

    return null;
  }

  const url = window.location.href;
  const title = document.title;
  const domain = window.location.hostname.replace(/^www\./, "");
  const video = findActiveVideo();

  if (!video) {
    return {
      url,
      title,
      timestamp_ms: 0,
      domain,
      has_video: false
    };
  }

  const rawTime =
    Number.isFinite(video.currentTime) && video.currentTime >= 0
      ? video.currentTime
      : 0;
  const timestamp_ms = Math.floor(rawTime * 1000);
  const seconds = Math.floor(rawTime);

  const video_id = extractYouTubeVideoId(url, domain);
  const direct_url = video_id
    ? `https://youtu.be/${encodeURIComponent(video_id)}?t=${seconds}`
    : undefined;

  try {
    video.pause();
  } catch (_) {
    // Ignore pause errors on restricted media elements.
  }

  const result = {
    url,
    title,
    timestamp_ms,
    domain,
    has_video: true
  };

  if (video_id) {
    result.video_id = video_id;
  }
  if (direct_url) {
    result.direct_url = direct_url;
  }

  return result;
})();
