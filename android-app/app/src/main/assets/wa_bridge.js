// Puente JS inyectado en web.whatsapp.com para vinculación por código y envío de stickers con audio.
(() => {
  if (window.__waasAndroidLoaded) return;
  window.__waasAndroidLoaded = true;

  const SOUND_PROPS = [
    "sound_stickers_consumption_enabled",
    "sound_stickers_creation_enabled",
    "sound_stickers_audio_playing_enabled"
  ];

  function notifyAndroidStatus(ready, detail, needsPairing, progress) {
    try {
      if (window.AndroidWA && typeof window.AndroidWA.onWaStatus === "function") {
        window.AndroidWA.onWaStatus(!!ready, String(detail || ""), !!needsPairing, Number(progress || 0));
      }
    } catch (_) {}
  }

  function notifyAndroidProgress(reqId, msg) {
    try {
      if (window.AndroidWA && typeof window.AndroidWA.onPublishProgress === "function") {
        window.AndroidWA.onPublishProgress(String(reqId), String(msg));
      }
    } catch (_) {}
  }

  function notifyAndroidResult(reqId, ok, msg) {
    try {
      if (window.AndroidWA && typeof window.AndroidWA.onPublishResult === "function") {
        window.AndroidWA.onPublishResult(String(reqId), !!ok, String(msg || ""));
      }
    } catch (_) {}
  }

  function notifyPairingResult(reqId, ok, codeOrError) {
    try {
      if (window.AndroidWA && typeof window.AndroidWA.onPairingResult === "function") {
        window.AndroidWA.onPairingResult(String(reqId), !!ok, String(codeOrError || ""));
      }
    } catch (_) {}
  }

  function hasLoader() {
    return typeof window.require === "function" && typeof window.__d === "function";
  }

  function ns(name) {
    if (typeof window.importNamespace === "function") {
      try {
        const m = window.importNamespace(name);
        if (m) return m;
      } catch (_) {}
    }
    return window.require(name);
  }

  function def(name) {
    const m = ns(name);
    return m && m.default !== undefined ? m.default : m;
  }

  async function loadModule(name, timeoutMs = 15000) {
    try { return ns(name); } catch (_) {}
    if (typeof window.requireLazy !== "function") throw new Error("Módulo " + name + " no disponible");
    await new Promise((resolve, reject) => {
      const t = setTimeout(() => reject(new Error("Tiempo agotado cargando " + name)), timeoutMs);
      window.requireLazy([name], () => { clearTimeout(t); resolve(); });
    });
    return ns(name);
  }

  function b64ToBytes(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function toB64(v) {
    if (v == null) return v;
    if (typeof v === "string") return v;
    const bytes = v instanceof ArrayBuffer ? new Uint8Array(v) : new Uint8Array(v.buffer || v);
    let s = "";
    for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
    return btoa(s);
  }

  async function sha256b64(bytes) {
    const h = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
    let s = "";
    for (let i = 0; i < h.length; i++) s += String.fromCharCode(h[i]);
    return btoa(s);
  }

  let forced = false;
  function forceSoundStickers() {
    if (forced) return true;
    try {
      const AB = ns("WAWebABProps");
      const orig = AB.getABPropConfigValue;
      if (orig && !orig.__waas) {
        const patched = function (name) {
          if (SOUND_PROPS.includes(name)) return true;
          return orig.apply(this, arguments);
        };
        patched.__waas = true;
        AB.getABPropConfigValue = patched;
      }
    } catch (_) {}

    let G = null;
    try { G = ns("WAWebSoundStickerGating"); } catch (_) {}
    const ok = () => {
      try {
        return G && G.isSoundStickerCreationEnabled() === true && G.isSoundStickerConsumptionEnabled() === true;
      } catch (_) {
        return false;
      }
    };
    if (G && !ok()) {
      try {
        G.isSoundStickerConsumptionEnabled = () => true;
        G.isSoundStickerCreationEnabled = () => true;
        G.isSoundStickerPlaybackEnabled = () => true;
      } catch (_) {}
    }
    forced = !!G && ok();
    return forced;
  }

  function getActiveChat() {
    return ns("WAWebChatCollection").ChatCollection.getActive() || null;
  }

  async function getSelfChat() {
    const Me = await loadModule("WAWebUserPrefsMeUser", 10000);
    const CC = (await loadModule("WAWebChatCollection", 10000)).ChatCollection;
    const getters = ["getMaybeMePnUser", "getMeUserOrThrow", "getMaybeMeLidUser"];
    const wids = [];
    for (const g of getters) {
      try {
        const wid = Me[g] && Me[g]();
        if (!wid) continue;
        wids.push(wid);
        const c = CC.get(wid) || CC.get(String(wid._serialized || wid));
        if (c) return c;
      } catch (_) {}
    }
    if (wids.length === 0) throw new Error("No se pudo encontrar tu chat propio en WhatsApp.");
    const FindChat = await loadModule("WAWebFindChatAction", 10000);
    let lastErr = null;
    for (const wid of wids) {
      try {
        const r = await FindChat.findOrCreateLatestChat(wid, "forwardSelectedModals");
        const chat = r && (r.chat || r);
        if (chat) return chat;
      } catch (e) {
        lastErr = e;
      }
    }
    throw (lastErr || new Error("No se pudo abrir tu chat propio en WhatsApp."));
  }

  const noopQpl = new Proxy({}, { get: () => () => undefined });

  async function loadDefault(name) {
    const m = await loadModule(name, 12000);
    return m && m.default !== undefined ? m.default : m;
  }

  async function uploadAudio(oggBytes, seconds, chat) {
    const oggBlob = new Blob([oggBytes], { type: "audio/ogg; codecs=opus" });
    const MT = (await loadModule("WAWebMmsMediaTypes", 12000)).MEDIA_TYPES;
    let uploadOrigin = 1;
    try { uploadOrigin = (await loadDefault("WAWebMediaGetUploadOriginForChat"))(chat); } catch (_) {}

    const params = {
      blob: oggBlob,
      type: MT.AUDIO,
      signal: new AbortController().signal,
      uploadQpl: noopQpl,
      uploadOrigin,
      fileOrigin: undefined,
      userUploadAttemptCount: 0,
      forwardedFromWeb: false,
      isViewOnce: false,
      isHdPhoto: false
    };

    let res;
    let mainErr = null;
    try {
      const metrics = (await loadDefault("WAWebCreateMediaUploadMetrics"))(params);
      const mainMgr = await loadDefault("WAWebUploadManagerMainThread");
      res = await mainMgr.encryptAndUpload(params, metrics);
    } catch (e1) {
      mainErr = formatErrorDetail(e1);
      try {
        const workerMgr = await loadDefault("WAWebUploadManager");
        res = await workerMgr.encryptAndUpload(params);
      } catch (e2) {
        const workerErr = formatErrorDetail(e2);
        throw new Error("Subida de audio falló [main=" + mainErr + " | worker=" + workerErr + "]");
      }
    }

    const filehash = await sha256b64(oggBytes);
    const stickerAudio = {
      deprecatedMms3Url: res.url || undefined,
      directPath: res.directPath,
      mediaKey: toB64(res.mediaKey),
      mediaKeyTimestamp: res.mediaKeyTimestamp,
      filehash,
      encFilehash: toB64(res.encFilehash),
      size: oggBytes.length,
      mimetype: "audio/ogg; codecs=opus",
      duration: seconds
    };

    let complete = true;
    try { complete = (await loadModule("WAWebSoundStickerUtils", 8000)).isCompleteStickerAudio(stickerAudio); } catch (_) {}
    if (complete !== true) {
      throw new Error("WhatsApp no validó el audio subido (isCompleteStickerAudio=" + complete + ")");
    }
    return stickerAudio;
  }

  async function sendSticker(chat, webpBytes, side, isAnimated, stickerAudio) {
    const webpBlob = new Blob([webpBytes], { type: "image/webp" });
    const Opaque = await loadDefault("WAWebMediaOpaqueData");
    const MediaPrep = await loadDefault("WAWebMediaPrep");
    const opaque = await Opaque.createFromData(webpBlob, "image/webp");
    const data = {
      type: "sticker",
      mediaBlob: opaque,
      mimetype: "image/webp",
      size: webpBlob.size,
      fullWidth: side || 512,
      fullHeight: side || 512,
      isAnimated: !!isAnimated,
      emojis: stickerAudio ? ["🔊"] : ["😀"]
    };
    const prep = new MediaPrep("sticker", Promise.resolve(data));
    const res = await prep.sendToChat({ chat, options: stickerAudio ? { stickerAudio } : {} });
    const OK = (await loadModule("WAWebSendMsgResultAction", 10000)).SendMsgResult.OK;
    if (!res || res.messageSendResult !== OK) {
      throw new Error("WhatsApp no pudo enviar el sticker (" + (res && res.messageSendResult) + ")");
    }
    return res.msg;
  }

  async function waitForAck(msg, timeoutMs = 25000) {
    const ACK = (await loadModule("WAWebAck", 10000)).ACK;
    const t0 = Date.now();
    while (Date.now() - t0 < timeoutMs) {
      const a = msg.ack;
      if (a >= ACK.SENT) return a;
      if (a < 0) throw new Error("Error de envío en WhatsApp (ack " + a + ")");
      await new Promise((r) => setTimeout(r, 300));
    }
    return msg.ack;
  }

  function formatPairingCode(raw) {
    const clean = String(raw || "").replace(/[^A-Za-z0-9]/g, "").toUpperCase();
    if (clean.length === 8) return clean.slice(0, 4) + "-" + clean.slice(4);
    return clean;
  }

  function scrapePairingCodeFromDom() {
    const el = document.querySelector("[data-link-code]");
    if (el) {
      const attr = el.getAttribute("data-link-code");
      if (attr && attr.replace(/[^A-Za-z0-9]/g, "").length === 8) return formatPairingCode(attr);
      const txt = (el.textContent || "").replace(/[^A-Za-z0-9]/g, "");
      if (txt.length === 8) return formatPairingCode(txt);
    }
    return null;
  }

  function findClickableByText(patterns) {
    const els = Array.from(document.querySelectorAll("button, span[role='button'], div[role='button'], a"));
    return els.find((el) => {
      const t = (el.textContent || "").trim().toLowerCase();
      return t && patterns.some((p) => t.includes(p));
    }) || null;
  }

  function setReactInputValue(input, value) {
    const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, "value").set;
    setter.call(input, value);
    input.dispatchEvent(new Event("input", { bubbles: true }));
    input.dispatchEvent(new Event("change", { bubbles: true }));
  }

  async function tryDomPairingFlow(digits) {
    const existingInput = document.querySelector("input[aria-label*='número' i], input[aria-label*='phone' i], input[type='text'], input[type='tel']");
    if (!existingInput) {
      const btn = findClickableByText([
        "vincular con número de teléfono",
        "conectar con número de teléfono",
        "link with phone number"
      ]);
      if (!btn) return null;
      btn.click();
      await new Promise((r) => setTimeout(r, 600));
    }

    const phoneInput = Array.from(document.querySelectorAll("input"))
      .find((i) => i.type === "text" || i.type === "tel" || /número|phone/i.test(i.getAttribute("aria-label") || ""));
    if (!phoneInput) return null;

    phoneInput.focus();
    setReactInputValue(phoneInput, "+" + digits);
    await new Promise((r) => setTimeout(r, 350));

    const nextBtn = findClickableByText(["siguiente", "next", "continuar", "continue"]);
    if (!nextBtn) return null;
    nextBtn.click();

    const t0 = Date.now();
    while (Date.now() - t0 < 6000) {
      const code = scrapePairingCodeFromDom();
      if (code) return code;
      await new Promise((r) => setTimeout(r, 200));
    }
    return null;
  }

  function hasLoginUiReady() {
    return !!document.querySelector("[data-ref], [data-link-code], input[type='tel'], input[aria-label*='teléfono' i], input[aria-label*='phone' i]") ||
      !!findClickableByText([
        "vincular con número de teléfono",
        "conectar con número de teléfono",
        "link with phone number"
      ]);
  }

  function formatErrorDetail(err) {
    if (!err) return "";
    if (typeof err === "string") return err;
    const parts = [];
    if (err.name && err.name !== "Error") parts.push(err.name);
    if (err.code != null) parts.push("code=" + err.code);
    if (err.status != null) parts.push("status=" + err.status);
    if (err.message && !parts.includes(err.message)) parts.push(err.message);
    return parts.join(": ") || String(err);
  }

  function classifyPairingError(rawErr) {
    const detail = String(rawErr || "").trim();
    const domText = (document.body && document.body.innerText ? document.body.innerText : "").toLowerCase();
    const combined = (detail + "\n" + domText).toLowerCase();

    if (combined.includes("companionhello") || combined.includes("429") ||
        combined.includes("rate") || combined.includes("too many") ||
        combined.includes("demasiados intentos") || combined.includes("try again later") ||
        combined.includes("espera antes") || combined.includes("wait a few")) {
      const codeTag = detail ? " [" + detail.slice(0, 60) + "]" : "";
      return "WhatsApp limitó temporalmente los códigos para este número" + codeTag +
        ". Espera 30 a 60 min sin pedir códigos nuevos, revisa no tener 4 dispositivos vinculados en WhatsApp y luego toca 'Reintentar conexión'.";
    }

    if (combined.includes("device limit") || combined.includes("límite de dispositivos") ||
        combined.includes("máximo de dispositivos") || combined.includes("4 devices")) {
      return "Alcanzaste el límite de 4 dispositivos vinculados en WhatsApp. Entra a WhatsApp → Dispositivos vinculados, cierra una sesión vieja y vuelve a intentar.";
    }

    if (combined.includes("número de teléfono no válido") || combined.includes("valid phone") ||
        combined.includes("invalid phone") || combined.includes("not a valid")) {
      return "WhatsApp no reconoció el número. Escríbelo completo con código de país (ej. +56912345678 o +5491123456789) sin espacios ni ceros iniciales extra.";
    }

    if (!navigator.onLine || combined.includes("offline") || combined.includes("network") ||
        combined.includes("disconnected") || combined.includes("socket") ||
        combined.includes("failed to fetch") || combined.includes("comprueba tu conexión") ||
        combined.includes("tiempo agotado")) {
      return "Se interrumpió la conexión con WhatsApp (o cambiaste de red). Toca 'Reintentar conexión' para abrir una sesión limpia y vuelve a pedir el código.";
    }

    const hint = detail ? " (" + detail.slice(0, 80) + ")" : "";
    return "No se pudo generar el código" + hint +
      ". Toca 'Reintentar conexión' o usa 'Vista respaldo' para ver el aviso directo de WhatsApp.";
  }

  let wasOffline = !navigator.onLine;
  window.addEventListener("offline", () => {
    wasOffline = true;
    if (!window.WAASAndroid || !window.WAASAndroid.isReady()) {
      notifyAndroidStatus(false, "Sin conexión a internet", false, 0);
    }
  });
  window.addEventListener("online", () => {
    if (wasOffline && (!window.WAASAndroid || !window.WAASAndroid.isReady())) {
      wasOffline = false;
      notifyAndroidStatus(false, "Red restaurada, reconectando WhatsApp...", false, 15);
      setTimeout(() => { try { location.reload(); } catch (_) {} }, 500);
    }
  });

  // Evita que WhatsApp Web entre en pausa cuando el usuario cambia a la app de WhatsApp para pegar el código
  let keepVisibleActive = false;
  try {
    const hiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, "hidden");
    const visDesc = Object.getOwnPropertyDescriptor(Document.prototype, "visibilityState");
    Object.defineProperty(document, "hidden", {
      configurable: true,
      get: () => (keepVisibleActive ? false : (hiddenDesc && hiddenDesc.get ? hiddenDesc.get.call(document) : false))
    });
    Object.defineProperty(document, "visibilityState", {
      configurable: true,
      get: () => (keepVisibleActive ? "visible" : (visDesc && visDesc.get ? visDesc.get.call(document) : "visible"))
    });
  } catch (_) {}

  const bridgeBootMs = Date.now();
  let cachedMeMod = null;
  let cachedCcMod = null;
  let weakModulesHooked = false;
  let lastFallbackProbeMs = 0;
  let sessionConfirmedReady = false;
  let readyLostSinceMs = 0;

  function ensureWeakModules() {
    if (weakModulesHooked || typeof window.requireWeak !== "function") return;
    weakModulesHooked = true;
    try {
      window.requireWeak("WAWebUserPrefsMeUser", (m) => { cachedMeMod = m; });
      window.requireWeak("WAWebChatCollection", (m) => { cachedCcMod = m; });
    } catch (_) {}
  }

  function detectSyncStatus(allowModuleProbe = true) {
    if (!navigator.onLine) {
      if (!sessionConfirmedReady) {
        return { ready: false, needsPairing: false, text: "Sin conexión a internet", progress: 0 };
      }
      return { ready: true, needsPairing: false, text: "Dispositivo vinculado", progress: 100 };
    }
    if (!hasLoader()) return { ready: false, needsPairing: false, text: "Cargando...", progress: 68 };

    ensureWeakModules();

    const hasPane = !!document.querySelector("#pane-side, [data-testid='chat-list']");
    const hasRealChats = !!document.querySelector(
      "#pane-side [role='listitem'], #pane-side [role='row'], [data-testid='cell-frame-container']"
    );
    const bodyText = (document.body && document.body.innerText ? document.body.innerText : "").toLowerCase();
    const isStillSyncingText =
      bodyText.includes("iniciando sesión") || bodyText.includes("logging in") ||
      bodyText.includes("cargando") || bodyText.includes("loading your chats") ||
      bodyText.includes("organizando mensajes") || bodyText.includes("organizing messages");

    let hasMe = false;
    let chatLen = 0;
    try {
      let CC = cachedCcMod;
      let Me = cachedMeMod;
      if (!Me && !CC && allowModuleProbe && typeof window.requireWeak !== "function" &&
          document.readyState === "complete" && Date.now() - bridgeBootMs > 4000 &&
          Date.now() - lastFallbackProbeMs > 2500) {
        lastFallbackProbeMs = Date.now();
        CC = ns("WAWebChatCollection");
        Me = ns("WAWebUserPrefsMeUser");
      }
      hasMe = !!(Me && (Me.getMaybeMePnUser?.() || Me.getMaybeMeLidUser?.()));
      chatLen = CC && CC.ChatCollection && CC.ChatCollection.length ? CC.ChatCollection.length : 0;
    } catch (_) {}

    const rawReady = (!isStillSyncingText && hasPane && (hasMe || hasRealChats)) ||
      (!isStillSyncingText && hasMe && chatLen > 0);

    if (rawReady) {
      sessionConfirmedReady = true;
      readyLostSinceMs = 0;
      return { ready: true, needsPairing: false, text: "Dispositivo vinculado", progress: 100 };
    }

    if (hasLoginUiReady()) {
      sessionConfirmedReady = false;
      readyLostSinceMs = 0;
      return { ready: false, needsPairing: true, text: "WhatsApp sin vincular", progress: 100 };
    }

    if (sessionConfirmedReady) {
      if (readyLostSinceMs === 0) readyLostSinceMs = Date.now();
      if (Date.now() - readyLostSinceMs < 6000) {
        return { ready: true, needsPairing: false, text: "Dispositivo vinculado", progress: 100 };
      }
      sessionConfirmedReady = false;
    }

    if (hasMe || hasPane || isStillSyncingText) {
      return { ready: false, needsPairing: false, text: "Cargando...", progress: hasMe ? 88 : 78 };
    }

    return { ready: false, needsPairing: false, text: "Cargando...", progress: 72 };
  }

  window.WAASAndroid = {
    isReady: () => detectSyncStatus().ready,

    setKeepVisible: (active) => {
      keepVisibleActive = !!active;
    },

    requestPairingCode: async (reqId, phoneNumber) => {
      try {
        if (!navigator.onLine) {
          throw new Error("Sin conexión a internet. Activa Wi-Fi o datos móviles y toca 'Reintentar conexión'.");
        }
        const digits = String(phoneNumber || "").replace(/\D/g, "");
        if (digits.length < 8) {
          throw new Error("Ingresa un número válido con código de país (ej. +56912345678).");
        }
        if (window.WAASAndroid.isReady()) {
          throw new Error("Tu WhatsApp ya está vinculado.");
        }

        // Esperar máximo 12 s a que termine de cargar el loader y la pantalla de inicio de WA
        const t0 = Date.now();
        while (Date.now() - t0 < 12000) {
          if (hasLoader() && hasLoginUiReady()) break;
          await new Promise((r) => setTimeout(r, 250));
        }
        if (!hasLoader()) {
          throw new Error("WhatsApp Web sigue cargando en segundo plano. Espera unos segundos o toca 'Reintentar conexión'.");
        }

        let code = scrapePairingCodeFromDom();
        let lastErr = null;

        if (!code) {
          try {
            const AltApi = await loadModule("WAWebAltDeviceLinkingApi", 10000);
            if (typeof AltApi.setPairingType === "function") {
              AltApi.setPairingType("ALT_DEVICE_LINKING");
            }
            if (typeof AltApi.initializeAltDeviceLinking === "function") {
              await AltApi.initializeAltDeviceLinking();
            }
            if (typeof AltApi.startAltLinkingFlow === "function") {
              code = await AltApi.startAltLinkingFlow(digits, true);
            }
            if (!code) {
              const tCode = Date.now();
              while (Date.now() - tCode < 4000) {
                code = scrapePairingCodeFromDom();
                if (code) break;
                await new Promise((r) => setTimeout(r, 200));
              }
            }
          } catch (err) {
            lastErr = formatErrorDetail(err);
          }
        }

        if (!code) {
          code = await tryDomPairingFlow(digits);
        }

        const formatted = formatPairingCode(code);
        if (!formatted || formatted.replace("-", "").length < 6) {
          throw new Error(classifyPairingError(lastErr));
        }
        keepVisibleActive = true;
        notifyPairingResult(reqId, true, formatted);
      } catch (e) {
        notifyPairingResult(reqId, false, (e && e.message) ? e.message : String(e));
      }
    },

    publishFromBase64: async (reqId, webpB64, oggB64, side, isAnimated, secondsAudio, targetMode) => {
      let step = "inicio";
      try {
        if (!window.WAASAndroid.isReady()) {
          throw new Error("WhatsApp todavía no terminó de sincronizar. Espera unos segundos.");
        }
        step = "forceSoundStickers";
        forceSoundStickers();

        step = "buscar-chat";
        notifyAndroidProgress(reqId, "Buscando tu chat...");
        const chat = targetMode === "abierto" ? (getActiveChat() || await getSelfChat()) : await getSelfChat();
        if (!chat) {
          throw new Error("No se encontró tu chat en WhatsApp.");
        }
        const webpBytes = b64ToBytes(webpB64);
        const hasAudio = !!(oggB64 && String(oggB64).length > 0 && Number(secondsAudio) > 0);
        let stickerAudio = null;

        if (hasAudio) {
          step = "subir-audio";
          notifyAndroidProgress(reqId, "Subiendo audio Opus...");
          const oggBytes = b64ToBytes(oggB64);
          stickerAudio = await uploadAudio(oggBytes, secondsAudio, chat);
        }

        step = "enviar-sticker";
        notifyAndroidProgress(reqId, hasAudio ? "Enviando sticker con sonido..." : "Enviando sticker...");
        const msg = await sendSticker(chat, webpBytes, side, isAnimated, stickerAudio);

        step = "esperar-ack";
        notifyAndroidProgress(reqId, "Confirmando entrega...");
        await waitForAck(msg);

        notifyAndroidResult(
          reqId,
          true,
          hasAudio ? "¡Sticker con sonido enviado a tu WhatsApp!" : "¡Sticker enviado a tu WhatsApp!"
        );
      } catch (e) {
        const detail = formatErrorDetail(e);
        notifyAndroidResult(reqId, false, "[paso=" + step + "] " + detail);
      }
    }
  };

  let lastKey = "";
  let statusTimer = null;

  function pollWaStatus() {
    // Si aparece el diálogo "Usar aquí", aceptarlo automáticamente
    const useHere = findClickableByText(["usar aquí", "use here"]);
    if (useHere) {
      try { useHere.click(); } catch (_) {}
    }

    const st = detectSyncStatus();
    if (st.ready) keepVisibleActive = false;
    const key = `${st.ready}|${st.needsPairing}|${st.text}|${st.progress}`;
    if (key !== lastKey) {
      lastKey = key;
      notifyAndroidStatus(st.ready, st.text, st.needsPairing, st.progress);
    }

    const nextMs = st.ready ? 1500 : 250;
    statusTimer = setTimeout(pollWaStatus, nextMs);
  }

  try {
    const obs = new MutationObserver(() => {
      if (!lastKey || !lastKey.startsWith("true|")) {
        const st = detectSyncStatus(false);
        const key = `${st.ready}|${st.needsPairing}|${st.text}|${st.progress}`;
        if (key !== lastKey) {
          lastKey = key;
          notifyAndroidStatus(st.ready, st.text, st.needsPairing, st.progress);
        }
      }
    });
    if (document.documentElement) {
      obs.observe(document.documentElement, { childList: true, subtree: true });
    }
  } catch (_) {}

  pollWaStatus();
})();
