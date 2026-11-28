(function () {
  const { invoke } = window.__TAURI__.core;
  const { listen } = window.__TAURI__.event;

  const modeAnimation = document.getElementById("mode-animation");
  const modePicker = document.getElementById("mode-picker");
  const modeGameToast = document.getElementById("mode-game-toast");

  const animationLabel = document.getElementById("animation-label");
  const pickerCard = document.getElementById("picker-card");
  const pickerClose = document.getElementById("picker-close");
  const mediaPreview = document.getElementById("media-preview");
  const mediaTitle = document.getElementById("media-title");
  const devicesList = document.getElementById("devices-list");

  const toastCard = document.getElementById("toast-card");
  const toastMessage = document.getElementById("toast-message");
  const toastCancel = document.getElementById("toast-cancel");
  const toastProgressBar = document.getElementById("toast-progress-bar");

  let currentMode = null;

  function hideAllModes() {
    modeAnimation.classList.add("hidden");
    modePicker.classList.add("hidden");
    modeGameToast.classList.add("hidden");
  }

  function deviceIcon(deviceType) {
    switch (deviceType) {
      case "android_tv":
        return "📺";
      case "android_mobile":
        return "📱";
      case "windows_pc":
        return "💻";
      default:
        return "📡";
    }
  }

  function deviceTypeLabel(deviceType) {
    switch (deviceType) {
      case "android_tv":
        return "Android TV";
      case "android_mobile":
        return "Android";
      case "windows_pc":
        return "Windows PC";
      default:
        return "Device";
    }
  }

  function renderDevices(devices) {
    devicesList.innerHTML = "";
    if (!devices || devices.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-devices";
      empty.textContent = "Устройства Anywatch в сети не найдены";
      devicesList.appendChild(empty);
      return;
    }

    for (const dev of devices) {
      const item = document.createElement("div");
      item.className = "device-item";

      const left = document.createElement("div");
      left.className = "device-left";

      const icon = document.createElement("span");
      icon.className = "device-icon";
      icon.textContent = deviceIcon(dev.device_type);

      const info = document.createElement("div");
      const name = document.createElement("div");
      name.className = "device-name";
      name.textContent = dev.device_name;

      const meta = document.createElement("div");
      meta.className = "device-meta";
      meta.textContent = `${deviceTypeLabel(dev.device_type)} • ${dev.ip}`;

      info.appendChild(name);
      info.appendChild(meta);
      left.appendChild(icon);
      left.appendChild(info);

      const actions = document.createElement("div");
      actions.className = "device-actions";

      if (dev.device_type === "android_tv" || dev.device_type === "android_mobile") {
        const streamBtn = document.createElement("button");
        streamBtn.className = "stream-btn";
        streamBtn.title = "Транслировать экран ПК через Sunshine";
        streamBtn.textContent = "🖥 Демка";
        streamBtn.addEventListener("click", async (e) => {
          e.stopPropagation();
          try {
            await invoke("start_sunshine_stream", {
              targetDeviceId: dev.device_id,
              appName: "Desktop",
              launchBigPicture: false,
            });
          } catch (err) {
            console.error("start_sunshine_stream error:", err);
            await invoke("hide_overlay");
          }
        });
        actions.appendChild(streamBtn);
      }

      const arrow = document.createElement("span");
      arrow.className = "device-arrow";
      arrow.textContent = "→";
      actions.appendChild(arrow);

      item.appendChild(left);
      item.appendChild(actions);

      item.addEventListener("click", async () => {
        try {
          await invoke("send_handoff", { targetDeviceId: dev.device_id });
        } catch (err) {
          console.error("send_handoff error:", err);
          await invoke("hide_overlay");
        }
      });

      devicesList.appendChild(item);
    }
  }

  function showAnimation(data) {
    currentMode = "animation";
    hideAllModes();
    const wave = modeAnimation.querySelector(".namedrop-wave");
    // Restart CSS animation cleanly
    const clone = wave.cloneNode(true);
    wave.parentNode.replaceChild(clone, wave);

    if (data && data.title) {
      animationLabel.textContent = `Anywatch • ${data.title}`;
    } else {
      animationLabel.textContent = "Anywatch Handoff";
    }
    modeAnimation.classList.remove("hidden");
  }

  function showPicker(data) {
    currentMode = "picker";
    hideAllModes();

    if (data && data.media && (data.media.title || data.media.url)) {
      mediaPreview.classList.remove("hidden");
      mediaTitle.textContent = data.media.title || data.media.url;
    } else {
      mediaPreview.classList.add("hidden");
    }

    renderDevices(data ? data.devices : []);
    modePicker.classList.remove("hidden");
  }

  function showGameToast(data) {
    currentMode = "game_toast";
    hideAllModes();
    const durationMs = (data && data.duration_ms) || 3000;
    if (data && data.message) {
      toastMessage.textContent = data.message;
    }

    toastProgressBar.style.animation = "none";
    // Trigger reflow to restart animation
    void toastProgressBar.offsetWidth;
    toastProgressBar.style.animation = `toastCountdown ${durationMs}ms linear forwards`;

    modeGameToast.classList.remove("hidden");
  }

  // Toggle click-through cursor events based on card hover
  for (const card of [pickerCard, toastCard]) {
    card.addEventListener("mouseenter", () => {
      invoke("set_overlay_interactive", { interactive: true }).catch(() => {});
    });
    card.addEventListener("mouseleave", () => {
      if (currentMode === "picker" || currentMode === "game_toast") {
        // Keep interactive while card is visible so keyboard/clicks still work reliably,
        // or set false if cursor leaves card area:
        invoke("set_overlay_interactive", { interactive: false }).catch(() => {});
      }
    });
  }

  pickerClose.addEventListener("click", () => {
    invoke("hide_overlay").catch(() => {});
  });

  toastCancel.addEventListener("click", () => {
    invoke("cancel_game_mode").catch(() => {});
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (currentMode === "game_toast") {
        invoke("cancel_game_mode").catch(() => {});
      } else if (currentMode === "picker") {
        invoke("hide_overlay").catch(() => {});
      }
    }
  });

  listen("overlay-mode", (event) => {
    const payload = event.payload || {};
    switch (payload.mode) {
      case "animation":
        showAnimation(payload.data);
        break;
      case "picker":
        showPicker(payload.data);
        break;
      case "game_toast":
        showGameToast(payload.data);
        break;
      default:
        hideAllModes();
        break;
    }
  });
})();
