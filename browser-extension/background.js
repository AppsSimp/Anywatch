const WS_URL = "ws://127.0.0.1:45456/ws/extension";
const STATE_HTTP_URL = "http://127.0.0.1:45456/extension/state";
const EXTRACT_COMMAND = "EXTRACT_AND_PAUSE";

const INITIAL_RECONNECT_MS = 1000;
const MAX_RECONNECT_MS = 30000;
const KEEPALIVE_INTERVAL_MS = 25000;

let ws = null;
let connectionStatus = "disconnected";
let lastError = null;
let lastHandoff = null;
let reconnectDelayMs = INITIAL_RECONNECT_MS;
let reconnectTimer = null;
let keepaliveTimer = null;

function clearTimers() {
  if (reconnectTimer !== null) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  if (keepaliveTimer !== null) {
    clearInterval(keepaliveTimer);
    keepaliveTimer = null;
  }
}

function startKeepalive() {
  if (keepaliveTimer !== null) {
    clearInterval(keepaliveTimer);
  }
  keepaliveTimer = setInterval(() => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      try {
        ws.send(JSON.stringify({ type: "PING" }));
      } catch (err) {
        lastError = err?.message || "Keepalive send failed";
      }
    }
  }, KEEPALIVE_INTERVAL_MS);
}

function scheduleReconnect() {
  if (reconnectTimer !== null) {
    return;
  }
  const delay = reconnectDelayMs;
  reconnectDelayMs = Math.min(reconnectDelayMs * 2, MAX_RECONNECT_MS);
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connectWebSocket();
  }, delay);
}

function connectWebSocket() {
  if (
    ws &&
    (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)
  ) {
    return;
  }

  clearTimers();
  connectionStatus = "connecting";

  try {
    ws = new WebSocket(WS_URL);
  } catch (err) {
    connectionStatus = "disconnected";
    lastError = err?.message || "Failed to create WebSocket";
    scheduleReconnect();
    return;
  }

  ws.onopen = () => {
    connectionStatus = "connected";
    lastError = null;
    reconnectDelayMs = INITIAL_RECONNECT_MS;
    startKeepalive();
  };

  ws.onmessage = async (event) => {
    let message;
    try {
      message = JSON.parse(event.data);
    } catch (_) {
      return;
    }

    if (message && message.command === EXTRACT_COMMAND) {
      try {
        const payload = await extractActiveTabState();
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify(payload));
        }
        lastHandoff = { ...payload, at: Date.now() };
      } catch (err) {
        lastError = err?.message || "Failed to extract active tab";
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(
            JSON.stringify({
              url: "",
              title: "",
              timestamp_ms: 0,
              domain: "",
              error: lastError
            })
          );
        }
      }
    }
  };

  ws.onerror = () => {
    lastError = "WebSocket connection error";
  };

  ws.onclose = () => {
    if (keepaliveTimer !== null) {
      clearInterval(keepaliveTimer);
      keepaliveTimer = null;
    }
    ws = null;
    connectionStatus = "disconnected";
    scheduleReconnect();
  };
}

/**
 * Query active tab and inject content.js to extract playback state and pause video.
 */
async function extractActiveTabState() {
  let tabs = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tabs || tabs.length === 0) {
    tabs = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
  }

  const tab = tabs && tabs[0];
  if (!tab || typeof tab.id !== "number") {
    throw new Error("No active browser tab found");
  }

  const tabUrl = tab.url || "";
  if (
    tabUrl.startsWith("chrome://") ||
    tabUrl.startsWith("edge://") ||
    tabUrl.startsWith("about:") ||
    tabUrl.startsWith("chrome-extension://")
  ) {
    throw new Error("Cannot inspect restricted browser page");
  }

  const results = await chrome.scripting.executeScript({
    target: { tabId: tab.id },
    files: ["content.js"]
  });

  const extracted = results && results[0] && results[0].result;
  if (!extracted) {
    throw new Error("No extraction result returned from content script");
  }

  const payload = {
    url: extracted.url,
    title: extracted.title,
    timestamp_ms: extracted.timestamp_ms,
    domain: extracted.domain
  };

  if (extracted.direct_url) {
    payload.direct_url = extracted.direct_url;
  }
  if (extracted.video_id) {
    payload.video_id = extracted.video_id;
  }

  return payload;
}

async function performManualHandoff() {
  const payload = await extractActiveTabState();

  try {
    const response = await fetch(STATE_HTTP_URL, {
      method: "POST",
      headers: {
        "Content-Type": "application/json"
      },
      body: JSON.stringify(payload)
    });

    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`);
    }

    lastHandoff = { ...payload, at: Date.now() };
    lastError = null;
    return { ok: true, transport: "http", payload };
  } catch (httpErr) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(payload));
      lastHandoff = { ...payload, at: Date.now() };
      return { ok: true, transport: "ws", payload };
    }
    const msg = httpErr?.message || "Daemon unreachable";
    lastError = msg;
    return { ok: false, error: msg };
  }
}

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (!message || !message.type) {
    return false;
  }

  if (message.type === "GET_STATUS") {
    sendResponse({
      status: connectionStatus,
      ws_url: WS_URL,
      last_error: lastError,
      last_handoff: lastHandoff
    });
    return false;
  }

  if (message.type === "RECONNECT") {
    reconnectDelayMs = INITIAL_RECONNECT_MS;
    connectWebSocket();
    sendResponse({ status: connectionStatus });
    return false;
  }

  if (message.type === "MANUAL_HANDOFF") {
    performManualHandoff()
      .then((res) => sendResponse(res))
      .catch((err) =>
        sendResponse({
          ok: false,
          error: err?.message || "Manual handoff failed"
        })
      );
    return true;
  }

  return false;
});

connectWebSocket();
