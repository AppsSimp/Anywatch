const statusDot = document.getElementById("status-dot");
const statusText = document.getElementById("status-text");
const metaText = document.getElementById("meta-text");
const handoffBtn = document.getElementById("handoff-btn");
const reconnectBtn = document.getElementById("reconnect-btn");
const feedbackEl = document.getElementById("feedback");

function formatDuration(ms) {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const hrs = Math.floor(totalSec / 3600);
  const mins = Math.floor((totalSec % 3600) / 60);
  const secs = totalSec % 60;
  if (hrs > 0) {
    return `${hrs}:${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
  }
  return `${mins}:${String(secs).padStart(2, "0")}`;
}

function renderStatus(response) {
  if (!response) {
    return;
  }

  const status = response.status || "disconnected";
  statusDot.className = `dot ${status}`;

  if (status === "connected") {
    statusText.textContent = "Connected";
    reconnectBtn.style.display = "none";
  } else if (status === "connecting") {
    statusText.textContent = "Connecting...";
    reconnectBtn.style.display = "none";
  } else {
    statusText.textContent = "Disconnected";
    reconnectBtn.style.display = "inline-block";
  }

  if (response.last_handoff && response.last_handoff.title) {
    const timeStr = formatDuration(response.last_handoff.timestamp_ms || 0);
    metaText.textContent = `Last: ${response.last_handoff.title} (${timeStr})`;
  } else if (response.last_error) {
    metaText.textContent = response.last_error;
  } else if (status === "connected") {
    metaText.textContent = "Ready for handoff";
  } else {
    metaText.textContent = "Local Anywatch daemon not detected";
  }
}

function refreshStatus() {
  chrome.runtime.sendMessage({ type: "GET_STATUS" }, (response) => {
    if (chrome.runtime.lastError) {
      statusDot.className = "dot disconnected";
      statusText.textContent = "Extension Error";
      metaText.textContent = chrome.runtime.lastError.message;
      return;
    }
    renderStatus(response);
  });
}

handoffBtn.addEventListener("click", () => {
  handoffBtn.disabled = true;
  feedbackEl.className = "feedback";
  feedbackEl.textContent = "Extracting active tab...";

  chrome.runtime.sendMessage({ type: "MANUAL_HANDOFF" }, (response) => {
    handoffBtn.disabled = false;

    if (chrome.runtime.lastError) {
      feedbackEl.className = "feedback error";
      feedbackEl.textContent = chrome.runtime.lastError.message;
      return;
    }

    if (response && response.ok) {
      const timeStr = formatDuration(response.payload?.timestamp_ms || 0);
      feedbackEl.className = "feedback success";
      feedbackEl.textContent = `Sent (${timeStr}) via ${response.transport.toUpperCase()}`;
      refreshStatus();
    } else {
      feedbackEl.className = "feedback error";
      feedbackEl.textContent = response?.error || "Handoff failed";
      refreshStatus();
    }
  });
});

reconnectBtn.addEventListener("click", () => {
  chrome.runtime.sendMessage({ type: "RECONNECT" }, () => {
    setTimeout(refreshStatus, 200);
  });
});

refreshStatus();
const pollTimer = setInterval(refreshStatus, 2000);
window.addEventListener("unload", () => clearInterval(pollTimer));
