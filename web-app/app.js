(() => {
  'use strict';

  const DB_NAME = 'CloakLensDB';
  const DB_VERSION = 1;
  const STORE_PHOTOS = 'photos';
  const STORE_ALBUMS = 'albums';
  const STORE_KEYSTORE = 'keystore';

  const LS_PIN_META = 'cloaklens_pin_meta_v1';
  const LS_SETTINGS = 'cloaklens_settings_v1';
  const LS_BIO_CRED = 'cloaklens_bio_cred_v1';
  const LS_ONBOARDED = 'cloaklens_onboarded_v1';

  const CLOAK2_MAGIC = new Uint8Array([0x43, 0x4c, 0x4f, 0x41, 0x4b, 0x32]); // "CLOAK2"
  const hasWebCrypto = Boolean(window.crypto && window.crypto.subtle);

  // --- App State ---
  let db = null;
  let masterKey = null; // CryptoKey (AES-GCM 256)
  let photos = []; // All vault media items (photos + videos)
  let albums = [];
  const thumbUrlCache = new Map(); // itemId -> thumbnail ObjectURL
  const mediaUrlCache = new Map(); // itemId -> full photo/video ObjectURL

  let currentFilter = 'all';
  let activeAlbumId = null;
  let searchQuery = '';
  let selectionMode = false;
  const selectedIds = new Set();
  let filteredPhotos = [];
  let viewerIndex = -1;

  // Camera & Video Capture State
  let cameraStream = null;
  let captureMode = 'photo'; // 'photo' | 'video'
  let facingMode = 'environment';
  let selectedDeviceId = '';
  let timerSeconds = 0;
  let torchOn = false;
  let micEnabled = true;
  let digitalZoom = 1;
  let deferredInstallPrompt = null;

  let mediaRecorder = null;
  let recordedChunks = [];
  let isRecording = false;
  let isPaused = false;
  let recStartTs = 0;
  let recPausedTotalMs = 0;
  let recPauseStartedAt = 0;
  let recTimerInterval = null;
  let fallbackPosterBytes = null;

  // Lock State
  let enteredPin = '';
  let failedAttempts = 0;
  let lockUntilTs = 0;
  let backgroundedAt = null;
  let isLocked = false;

  // --- Helpers ---
  const $ = (id) => document.getElementById(id);

  const safeLS = {
    get(k) { try { return localStorage.getItem(k); } catch (_) { return null; } },
    set(k, v) { try { localStorage.setItem(k, v); } catch (_) {} },
    remove(k) { try { localStorage.removeItem(k); } catch (_) {} }
  };

  function getSettings() {
    try {
      const parsed = JSON.parse(safeLS.get(LS_SETTINGS) || '{}');
      return {
        autoLockSeconds: parsed.autoLockSeconds ?? 0,
        biometricEnabled: Boolean(parsed.biometricEnabled)
      };
    } catch (_) {
      return { autoLockSeconds: 0, biometricEnabled: false };
    }
  }

  function saveSettings(next) {
    safeLS.set(LS_SETTINGS, JSON.stringify(next));
  }

  function getPinMeta() {
    try {
      const raw = safeLS.get(LS_PIN_META);
      return raw ? JSON.parse(raw) : null;
    } catch (_) {
      return null;
    }
  }

  function showToast(msg) {
    const el = $('toast');
    el.textContent = msg;
    el.classList.add('visible');
    clearTimeout(el._timer);
    el._timer = setTimeout(() => el.classList.remove('visible'), 2700);
  }

  function formatBytes(bytes) {
    if (!bytes) return '0 KB';
    if (bytes < 1024 * 1024) return Math.round(bytes / 1024) + ' KB';
    return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
  }

  function formatDuration(sec) {
    const total = Math.max(0, Math.round(sec || 0));
    const m = Math.floor(total / 60);
    const s = total % 60;
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }

  function formatDate(ts) {
    return new Date(ts).toLocaleString(undefined, {
      month: 'short',
      day: 'numeric',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit'
    });
  }

  function getItemMediaType(item) {
    return item.mediaType === 'video' ? 'video' : 'photo';
  }

  function getItemMimeType(item) {
    if (item.mimeType) return item.mimeType;
    return getItemMediaType(item) === 'video' ? 'video/webm' : 'image/jpeg';
  }

  function extensionFromMime(mime, mediaType) {
    const lower = (mime || '').toLowerCase();
    if (mediaType === 'video') {
      if (lower.includes('mp4')) return 'mp4';
      if (lower.includes('quicktime')) return 'mov';
      if (lower.includes('x-matroska') || lower.includes('mkv')) return 'mkv';
      return 'webm';
    }
    if (lower.includes('png')) return 'png';
    if (lower.includes('webp')) return 'webp';
    return 'jpg';
  }

  function b64FromBytes(bytes) {
    let bin = '';
    const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const chunk = 0x4000;
    for (let i = 0; i < arr.length; i += chunk) {
      bin += String.fromCharCode(...arr.subarray(i, i + chunk));
    }
    return btoa(bin);
  }

  function bytesFromB64(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function uint32ToBytesBE(num) {
    const buf = new ArrayBuffer(4);
    new DataView(buf).setUint32(0, num >>> 0, false);
    return new Uint8Array(buf);
  }

  function bytesToUint32BE(bytes) {
    const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    return new DataView(arr.buffer, arr.byteOffset, 4).getUint32(0, false);
  }

  function clearElChildren(el) {
    while (el.firstChild) el.removeChild(el.firstChild);
  }

  // --- IndexedDB ---
  function openDB() {
    if (db) return Promise.resolve(db);
    return new Promise((resolve, reject) => {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = (e) => {
        const d = e.target.result;
        if (!d.objectStoreNames.contains(STORE_PHOTOS)) {
          d.createObjectStore(STORE_PHOTOS, { keyPath: 'id' });
        }
        if (!d.objectStoreNames.contains(STORE_ALBUMS)) {
          d.createObjectStore(STORE_ALBUMS, { keyPath: 'id' });
        }
        if (!d.objectStoreNames.contains(STORE_KEYSTORE)) {
          d.createObjectStore(STORE_KEYSTORE, { keyPath: 'id' });
        }
      };
      req.onsuccess = (e) => {
        db = e.target.result;
        resolve(db);
      };
      req.onerror = () => reject(req.error);
    });
  }

  async function idbGetAll(storeName) {
    const d = await openDB();
    return new Promise((resolve) => {
      const tx = d.transaction(storeName, 'readonly');
      const req = tx.objectStore(storeName).getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => resolve([]);
    });
  }

  async function idbGet(storeName, id) {
    const d = await openDB();
    return new Promise((resolve) => {
      const tx = d.transaction(storeName, 'readonly');
      const req = tx.objectStore(storeName).get(id);
      req.onsuccess = () => resolve(req.result || null);
      req.onerror = () => resolve(null);
    });
  }

  async function idbPut(storeName, value) {
    const d = await openDB();
    return new Promise((resolve, reject) => {
      const tx = d.transaction(storeName, 'readwrite');
      tx.objectStore(storeName).put(value);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  async function idbDelete(storeName, id) {
    const d = await openDB();
    return new Promise((resolve) => {
      const tx = d.transaction(storeName, 'readwrite');
      tx.objectStore(storeName).delete(id);
      tx.oncomplete = () => resolve();
      tx.onerror = () => resolve();
    });
  }

  async function idbClear(storeName) {
    const d = await openDB();
    return new Promise((resolve) => {
      const tx = d.transaction(storeName, 'readwrite');
      tx.objectStore(storeName).clear();
      tx.oncomplete = () => resolve();
      tx.onerror = () => resolve();
    });
  }

  // --- WebCrypto AES-256-GCM & Key Wrapping ---
  async function deriveAesKeyFromSecret(secret, saltBytes, iterations = 100000) {
    const enc = new TextEncoder().encode(secret);
    const keyMaterial = await crypto.subtle.importKey('raw', enc, 'PBKDF2', false, ['deriveKey', 'deriveBits']);
    return crypto.subtle.deriveKey(
      { name: 'PBKDF2', salt: saltBytes, iterations, hash: 'SHA-256' },
      keyMaterial,
      { name: 'AES-GCM', length: 256 },
      false,
      ['encrypt', 'decrypt', 'wrapKey', 'unwrapKey']
    );
  }

  async function hashPinWithSalt(pin, saltBytes) {
    const enc = new TextEncoder().encode(pin);
    const keyMaterial = await crypto.subtle.importKey('raw', enc, 'PBKDF2', false, ['deriveBits']);
    const bits = await crypto.subtle.deriveBits(
      { name: 'PBKDF2', salt: saltBytes, iterations: 100000, hash: 'SHA-256' },
      keyMaterial,
      256
    );
    return b64FromBytes(new Uint8Array(bits));
  }

  async function ensureDeviceWrappingKey() {
    const rec = await idbGet(STORE_KEYSTORE, 'device_wrap_key');
    if (rec && rec.key) return rec.key;
    const key = await crypto.subtle.generateKey(
      { name: 'AES-GCM', length: 256 },
      false,
      ['wrapKey', 'unwrapKey']
    );
    await idbPut(STORE_KEYSTORE, { id: 'device_wrap_key', key });
    return key;
  }

  async function ensureUnlockedMasterKeyWithoutPin() {
    if (!hasWebCrypto) return null;
    const stored = await idbGet(STORE_KEYSTORE, 'master_wrapped_device');
    const wrapKey = await ensureDeviceWrappingKey();
    if (stored && stored.wrapped && stored.iv) {
      return crypto.subtle.unwrapKey(
        'raw',
        stored.wrapped,
        wrapKey,
        { name: 'AES-GCM', iv: stored.iv },
        { name: 'AES-GCM', length: 256 },
        true,
        ['encrypt', 'decrypt']
      );
    }
    const newMaster = await crypto.subtle.generateKey(
      { name: 'AES-GCM', length: 256 },
      true,
      ['encrypt', 'decrypt']
    );
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const wrapped = await crypto.subtle.wrapKey('raw', newMaster, wrapKey, { name: 'AES-GCM', iv });
    await idbPut(STORE_KEYSTORE, { id: 'master_wrapped_device', wrapped, iv });
    return newMaster;
  }

  async function unlockMasterKeyWithPin(pin) {
    const meta = getPinMeta();
    if (!meta) return false;
    if (!hasWebCrypto) {
      return meta.plainFallback === pin;
    }
    const salt = bytesFromB64(meta.salt);
    const candidateHash = await hashPinWithSalt(pin, salt);
    if (candidateHash !== meta.hash) return false;

    const pinWrapKey = await deriveAesKeyFromSecret(pin, salt);
    const rec = await idbGet(STORE_KEYSTORE, 'master_wrapped_pin');
    if (rec && rec.wrapped && rec.iv) {
      masterKey = await crypto.subtle.unwrapKey(
        'raw',
        rec.wrapped,
        pinWrapKey,
        { name: 'AES-GCM', iv: rec.iv },
        { name: 'AES-GCM', length: 256 },
        true,
        ['encrypt', 'decrypt']
      );
    }
    return true;
  }

  async function enableOrUpdatePin(pin) {
    if (!hasWebCrypto) {
      safeLS.set(LS_PIN_META, JSON.stringify({ plainFallback: pin, length: pin.length }));
      safeLS.set(LS_ONBOARDED, '1');
      return;
    }
    if (!masterKey) {
      masterKey = await ensureUnlockedMasterKeyWithoutPin();
    }
    const salt = crypto.getRandomValues(new Uint8Array(16));
    const hash = await hashPinWithSalt(pin, salt);
    const pinWrapKey = await deriveAesKeyFromSecret(pin, salt);
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const wrapped = await crypto.subtle.wrapKey('raw', masterKey, pinWrapKey, { name: 'AES-GCM', iv });
    await idbPut(STORE_KEYSTORE, { id: 'master_wrapped_pin', wrapped, iv });
    await idbDelete(STORE_KEYSTORE, 'master_wrapped_device');
    safeLS.set(LS_PIN_META, JSON.stringify({ salt: b64FromBytes(salt), hash, length: pin.length }));
    safeLS.set(LS_ONBOARDED, '1');
  }

  async function disablePin() {
    if (hasWebCrypto && masterKey) {
      const wrapKey = await ensureDeviceWrappingKey();
      const iv = crypto.getRandomValues(new Uint8Array(12));
      const wrapped = await crypto.subtle.wrapKey('raw', masterKey, wrapKey, { name: 'AES-GCM', iv });
      await idbPut(STORE_KEYSTORE, { id: 'master_wrapped_device', wrapped, iv });
      await idbDelete(STORE_KEYSTORE, 'master_wrapped_pin');
      await idbDelete(STORE_KEYSTORE, 'master_wrapped_bio');
    }
    safeLS.remove(LS_PIN_META);
    safeLS.remove(LS_BIO_CRED);
    const s = getSettings();
    s.biometricEnabled = false;
    saveSettings(s);
  }

  async function encryptBlobBytes(uint8) {
    if (!uint8) return { encrypted: false, iv: null, buffer: null };
    if (!hasWebCrypto || !masterKey) {
      return { encrypted: false, iv: null, buffer: uint8.buffer.slice(uint8.byteOffset, uint8.byteOffset + uint8.byteLength) };
    }
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const cipherBuf = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, masterKey, uint8);
    return { encrypted: true, iv, buffer: cipherBuf };
  }

  async function decryptRawBytes(item) {
    if (!item.encrypted || !hasWebCrypto || !masterKey) {
      return new Uint8Array(item.cipherData);
    }
    const plainBuf = await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: item.iv },
      masterKey,
      item.cipherData
    );
    return new Uint8Array(plainBuf);
  }

  async function decryptThumbBytes(item) {
    if (item.thumbData) {
      if (!item.thumbEncrypted || !hasWebCrypto || !masterKey) {
        return new Uint8Array(item.thumbData);
      }
      const plainBuf = await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: item.thumbIv },
        masterKey,
        item.thumbData
      );
      return new Uint8Array(plainBuf);
    }
    if (getItemMediaType(item) === 'photo') {
      return decryptRawBytes(item);
    }
    return null;
  }

  async function decryptItemToObjectUrl(item) {
    if (mediaUrlCache.has(item.id)) return mediaUrlCache.get(item.id);
    const bytes = await decryptRawBytes(item);
    const blob = new Blob([bytes], { type: getItemMimeType(item) });
    const url = URL.createObjectURL(blob);
    mediaUrlCache.set(item.id, url);
    return url;
  }

  async function decryptThumbToObjectUrl(item) {
    if (thumbUrlCache.has(item.id)) return thumbUrlCache.get(item.id);
    if (item.thumbData) {
      const bytes = await decryptThumbBytes(item);
      if (bytes) {
        const url = URL.createObjectURL(new Blob([bytes], { type: 'image/jpeg' }));
        thumbUrlCache.set(item.id, url);
        return url;
      }
    }
    if (getItemMediaType(item) === 'photo') {
      const url = await decryptItemToObjectUrl(item);
      thumbUrlCache.set(item.id, url);
      return url;
    }
    return null;
  }

  function revokeItemCachedUrls(id) {
    const t = thumbUrlCache.get(id);
    const m = mediaUrlCache.get(id);
    if (t) URL.revokeObjectURL(t);
    if (m && m !== t) URL.revokeObjectURL(m);
    thumbUrlCache.delete(id);
    mediaUrlCache.delete(id);
  }

  function clearDecryptedMemoryCache() {
    const seen = new Set();
    for (const url of thumbUrlCache.values()) {
      if (!seen.has(url)) {
        URL.revokeObjectURL(url);
        seen.add(url);
      }
    }
    for (const url of mediaUrlCache.values()) {
      if (!seen.has(url)) {
        URL.revokeObjectURL(url);
        seen.add(url);
      }
    }
    thumbUrlCache.clear();
    mediaUrlCache.clear();
  }

  // --- WebAuthn Biometric Unlock ---
  async function registerBiometricCredential() {
    if (!window.PublicKeyCredential || !hasWebCrypto || !masterKey) {
      throw new Error('Biometric WebAuthn requires HTTPS or localhost on a supported device.');
    }
    const userId = crypto.getRandomValues(new Uint8Array(16));
    const challenge = crypto.getRandomValues(new Uint8Array(32));
    const cred = await navigator.credentials.create({
      publicKey: {
        challenge,
        rp: { name: 'CloakLens Private Vault' },
        user: { id: userId, name: 'vault-owner', displayName: 'Vault Owner' },
        pubKeyCredParams: [{ type: 'public-key', alg: -7 }, { type: 'public-key', alg: -257 }],
        authenticatorSelection: { authenticatorAttachment: 'platform', userVerification: 'required' },
        timeout: 60000
      }
    });
    if (!cred) throw new Error('Registration cancelled');

    const credIdB64 = b64FromBytes(new Uint8Array(cred.rawId));
    safeLS.set(LS_BIO_CRED, credIdB64);

    const bioWrapKey = await crypto.subtle.generateKey(
      { name: 'AES-GCM', length: 256 },
      false,
      ['wrapKey', 'unwrapKey']
    );
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const wrapped = await crypto.subtle.wrapKey('raw', masterKey, bioWrapKey, { name: 'AES-GCM', iv });
    await idbPut(STORE_KEYSTORE, { id: 'master_wrapped_bio', wrapped, iv, bioWrapKey });
  }

  async function unlockWithBiometric() {
    const credIdB64 = safeLS.get(LS_BIO_CRED);
    if (!credIdB64 || !window.PublicKeyCredential) return false;
    const challenge = crypto.getRandomValues(new Uint8Array(32));
    const assertion = await navigator.credentials.get({
      publicKey: {
        challenge,
        allowCredentials: [{ id: bytesFromB64(credIdB64), type: 'public-key' }],
        userVerification: 'required',
        timeout: 60000
      }
    });
    if (!assertion) return false;

    const rec = await idbGet(STORE_KEYSTORE, 'master_wrapped_bio');
    if (!rec || !rec.wrapped || !rec.bioWrapKey) return false;
    masterKey = await crypto.subtle.unwrapKey(
      'raw',
      rec.wrapped,
      rec.bioWrapKey,
      { name: 'AES-GCM', iv: rec.iv },
      { name: 'AES-GCM', length: 256 },
      true,
      ['encrypt', 'decrypt']
    );
    return true;
  }

  // --- Dialog Helper ---
  function openDialog({ title, message, mode = 'confirm', defaultVal = '', inputType = 'text', options = [] }) {
    return new Promise((resolve) => {
      const modal = $('dialogModal');
      const input = $('dialogInput');
      const select = $('dialogSelect');
      $('dialogTitle').textContent = title;
      $('dialogMessage').textContent = message || '';

      input.classList.add('hidden');
      select.classList.add('hidden');

      if (mode === 'prompt') {
        input.type = inputType;
        input.value = defaultVal;
        input.classList.remove('hidden');
        setTimeout(() => input.focus(), 40);
      } else if (mode === 'select') {
        clearElChildren(select);
        options.forEach((o) => {
          const opt = document.createElement('option');
          opt.value = o.value;
          opt.textContent = o.label;
          select.appendChild(opt);
        });
        select.classList.remove('hidden');
      }

      modal.classList.remove('hidden');

      const cleanup = (result) => {
        modal.classList.add('hidden');
        $('dialogOkBtn').onclick = null;
        $('dialogCancelBtn').onclick = null;
        input.onkeydown = null;
        resolve(result);
      };

      $('dialogCancelBtn').onclick = () => cleanup(null);
      $('dialogOkBtn').onclick = () => {
        if (mode === 'prompt') cleanup(input.value);
        else if (mode === 'select') cleanup(select.value);
        else cleanup(true);
      };
      input.onkeydown = (e) => {
        if (e.key === 'Enter') $('dialogOkBtn').click();
      };
    });
  }

  // --- Security Indicators ---
  function updateHeaderSecurityState() {
    const hasPin = Boolean(getPinMeta());
    $('lockNowBtn').classList.toggle('hidden', !hasPin);
    $('setPinPromptBtn').classList.toggle('hidden', hasPin);
    $('insecureBanner').classList.toggle('hidden', window.isSecureContext);
  }

  // --- Render Albums & Gallery ---
  function renderAlbumControls() {
    const albumRow = $('albumRow');
    clearElChildren(albumRow);

    const allBtn = document.createElement('button');
    allBtn.type = 'button';
    allBtn.className = `chip ${activeAlbumId === null ? 'album-active' : ''}`;
    allBtn.textContent = 'All Albums';
    allBtn.onclick = () => {
      activeAlbumId = null;
      renderAlbumControls();
      renderGallery();
    };
    albumRow.appendChild(allBtn);

    albums.forEach((alb) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `chip ${activeAlbumId === alb.id ? 'album-active' : ''}`;
      btn.textContent = `📁 ${alb.name}`;
      btn.onclick = () => {
        activeAlbumId = activeAlbumId === alb.id ? null : alb.id;
        renderAlbumControls();
        renderGallery();
      };
      albumRow.appendChild(btn);
    });

    const newBtn = document.createElement('button');
    newBtn.type = 'button';
    newBtn.className = 'chip new-album';
    newBtn.textContent = '+ New Album';
    newBtn.onclick = async () => {
      const name = await openDialog({
        title: 'Create Private Album',
        message: 'Organize photos & videos inside your encrypted vault.',
        mode: 'prompt'
      });
      if (name && name.trim()) {
        const alb = { id: 'alb_' + Date.now(), name: name.trim().slice(0, 32), createdAt: Date.now() };
        await idbPut(STORE_ALBUMS, alb);
        albums.push(alb);
        renderAlbumControls();
        renderCameraAlbumDropdown();
        showToast(`Created "${alb.name}"`);
      }
    };
    albumRow.appendChild(newBtn);

    renderCameraAlbumDropdown();
  }

  function renderCameraAlbumDropdown() {
    const sel = $('cameraAlbumSelect');
    const prev = sel.value;
    clearElChildren(sel);
    const rootOpt = document.createElement('option');
    rootOpt.value = '';
    rootOpt.textContent = 'Encrypted • Vault Root';
    sel.appendChild(rootOpt);

    albums.forEach((a) => {
      const opt = document.createElement('option');
      opt.value = a.id;
      opt.textContent = `Encrypted • ${a.name}`;
      sel.appendChild(opt);
    });
    if (activeAlbumId) sel.value = activeAlbumId;
    else if (prev) sel.value = prev;
  }

  function updateSelectionHeader() {
    const hasSel = selectionMode || selectedIds.size > 0;
    $('normalHeader').classList.toggle('hidden', hasSel);
    $('selectionHeader').classList.toggle('hidden', !hasSel);
    $('bottomDock').classList.toggle('hidden', hasSel);
    $('selectionCount').textContent = `${selectedIds.size} selected`;
    $('toggleSelectModeBtn').classList.toggle('active', selectionMode);
  }

  async function renderGallery() {
    photos.sort((a, b) => b.createdAt - a.createdAt);
    const totalBytes = photos.reduce((s, p) => s + (p.size || 0), 0);
    const photoCount = photos.filter((p) => getItemMediaType(p) === 'photo').length;
    const videoCount = photos.filter((p) => getItemMediaType(p) === 'video').length;
    const encLabel = hasWebCrypto ? 'AES-GCM Private Vault' : 'Local Private Vault';

    const parts = [];
    if (photoCount || !videoCount) parts.push(`${photoCount} photo${photoCount === 1 ? '' : 's'}`);
    if (videoCount) parts.push(`${videoCount} video${videoCount === 1 ? '' : 's'}`);
    $('storageBadge').textContent = `${encLabel} • ${parts.join(', ')} (${formatBytes(totalBytes)})`;

    // Update camera last thumbnail
    const lastThumb = $('lastThumbPreview');
    clearElChildren(lastThumb);
    if (photos.length > 0) {
      try {
        const u = await decryptThumbToObjectUrl(photos[0]);
        if (u) {
          const tImg = document.createElement('img');
          tImg.src = u;
          tImg.alt = 'Last capture';
          lastThumb.appendChild(tImg);
        } else {
          lastThumb.textContent = getItemMediaType(photos[0]) === 'video' ? '▶' : String(photos.length);
        }
      } catch (_) {
        lastThumb.textContent = String(photos.length);
      }
    } else {
      lastThumb.textContent = '0';
    }

    const albumMap = new Map(albums.map((a) => [a.id, a.name]));
    const q = searchQuery.toLowerCase();

    filteredPhotos = photos.filter((p) => {
      const mType = getItemMediaType(p);
      if (activeAlbumId && p.albumId !== activeAlbumId) return false;
      if (currentFilter === 'photos' && mType !== 'photo') return false;
      if (currentFilter === 'videos' && mType !== 'video') return false;
      if (currentFilter === 'favorites' && !p.favorite) return false;
      if (currentFilter === 'camera' && p.source !== 'camera') return false;
      if (currentFilter === 'imported' && p.source !== 'imported') return false;
      if (q) {
        const noteStr = (p.note || '').toLowerCase();
        const albStr = (albumMap.get(p.albumId) || '').toLowerCase();
        const dateStr = formatDate(p.createdAt).toLowerCase();
        const typeStr = mType;
        if (!noteStr.includes(q) && !albStr.includes(q) && !dateStr.includes(q) && !typeStr.includes(q)) return false;
      }
      return true;
    });

    const grid = $('photoGrid');
    clearElChildren(grid);

    if (filteredPhotos.length === 0) {
      $('emptyTitle').textContent = photos.length === 0 ? 'Your private vault is empty' : 'No matching items';
      $('emptyState').classList.remove('hidden');
      return;
    }
    $('emptyState').classList.add('hidden');

    for (let idx = 0; idx < filteredPhotos.length; idx++) {
      const p = filteredPhotos[idx];
      const mType = getItemMediaType(p);
      const card = document.createElement('button');
      card.type = 'button';
      card.className = `photo-card ${selectedIds.has(p.id) ? 'selected' : ''} ${p.note ? 'has-note' : ''}`;

      if (mType === 'video' && !p.thumbData) {
        const ph = document.createElement('div');
        ph.className = 'video-placeholder';
        ph.textContent = '▶';
        card.appendChild(ph);
      } else {
        const img = document.createElement('img');
        img.alt = mType === 'video' ? 'Private video thumbnail' : 'Private photo';
        img.loading = 'lazy';
        decryptThumbToObjectUrl(p).then((url) => {
          if (url) img.src = url;
        }).catch(() => {});
        card.appendChild(img);
      }

      if (mType === 'video') {
        const vBadge = document.createElement('span');
        vBadge.className = 'card-video-badge';
        vBadge.textContent = p.durationSec ? `▶ ${formatDuration(p.durationSec)}` : '▶ Video';
        card.appendChild(vBadge);
      }

      if (p.favorite) {
        const fav = document.createElement('span');
        fav.className = 'card-fav';
        fav.textContent = '♥';
        card.appendChild(fav);
      }

      if (selectedIds.has(p.id)) {
        const chk = document.createElement('span');
        chk.className = 'card-check';
        chk.textContent = '✓';
        card.appendChild(chk);
      }

      if (p.note) {
        const noteEl = document.createElement('span');
        noteEl.className = 'card-note';
        noteEl.textContent = p.note;
        card.appendChild(noteEl);
      }

      let pressTimer = null;
      card.addEventListener('pointerdown', () => {
        pressTimer = setTimeout(() => {
          selectionMode = true;
          selectedIds.add(p.id);
          updateSelectionHeader();
          renderGallery();
        }, 420);
      });
      card.addEventListener('pointerup', () => clearTimeout(pressTimer));
      card.addEventListener('pointerleave', () => clearTimeout(pressTimer));

      card.addEventListener('click', () => {
        if (selectionMode || selectedIds.size > 0) {
          if (selectedIds.has(p.id)) selectedIds.delete(p.id);
          else selectedIds.add(p.id);
          updateSelectionHeader();
          renderGallery();
        } else {
          openViewer(idx);
        }
      });

      grid.appendChild(card);
    }
  }

  // --- Media Saving & Thumbnail Generation ---
  function canvasToJpegBytes(canvas, quality = 0.9) {
    return new Promise((resolve) => {
      canvas.toBlob(async (blob) => {
        if (!blob) {
          resolve(new Uint8Array(0));
          return;
        }
        const buf = await blob.arrayBuffer();
        resolve(new Uint8Array(buf));
      }, 'image/jpeg', quality);
    });
  }

  async function makeImageThumbnailBytes(imgEl, maxDim = 420) {
    let w = imgEl.naturalWidth || imgEl.videoWidth || imgEl.width || 420;
    let h = imgEl.naturalHeight || imgEl.videoHeight || imgEl.height || 420;
    if (w > maxDim || h > maxDim) {
      if (w > h) {
        h = Math.max(1, Math.round((h * maxDim) / w));
        w = maxDim;
      } else {
        w = Math.max(1, Math.round((w * maxDim) / h));
        h = maxDim;
      }
    }
    const c = document.createElement('canvas');
    c.width = w;
    c.height = h;
    c.getContext('2d').drawImage(imgEl, 0, 0, w, h);
    return canvasToJpegBytes(c, 0.8);
  }

  async function saveMediaItemToVault({
    id = null,
    createdAt = null,
    favorite = false,
    note = '',
    dataBytes,
    thumbBytes = null,
    mediaType = 'photo',
    mimeType = 'image/jpeg',
    durationSec = 0,
    width = 0,
    height = 0,
    source = 'camera',
    albumId = null
  }) {
    const encData = await encryptBlobBytes(dataBytes);
    const encThumb = thumbBytes && thumbBytes.byteLength > 0
      ? await encryptBlobBytes(thumbBytes)
      : { encrypted: false, iv: null, buffer: null };

    const item = {
      id: id || ((mediaType === 'video' ? 'vd_' : 'ph_') + Date.now() + '_' + Math.random().toString(36).slice(2, 7)),
      createdAt: createdAt || Date.now(),
      albumId: albumId || null,
      source,
      mediaType,
      mimeType,
      durationSec: Number(durationSec) || 0,
      width: Number(width) || 0,
      height: Number(height) || 0,
      favorite: Boolean(favorite),
      note: note || '',
      size: dataBytes.byteLength,
      encrypted: encData.encrypted,
      iv: encData.iv,
      cipherData: encData.buffer,
      thumbEncrypted: encThumb.encrypted,
      thumbIv: encThumb.iv,
      thumbData: encThumb.buffer
    };
    await idbPut(STORE_PHOTOS, item);
    photos.unshift(item);
    return item;
  }

  function extractVideoMetadataAndThumb(blob) {
    return new Promise((resolve) => {
      const url = URL.createObjectURL(blob);
      const vid = document.createElement('video');
      vid.muted = true;
      vid.playsInline = true;
      vid.preload = 'metadata';

      let settled = false;
      const finish = (meta) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        URL.revokeObjectURL(url);
        vid.removeAttribute('src');
        vid.load();
        resolve(meta);
      };

      const timer = setTimeout(() => finish({ durationSec: 0, width: 0, height: 0, thumbBytes: null }), 4000);

      const captureFrame = async () => {
        try {
          const thumbBytes = await makeImageThumbnailBytes(vid, 420);
          finish({
            durationSec: Number.isFinite(vid.duration) ? vid.duration : 0,
            width: vid.videoWidth || 0,
            height: vid.videoHeight || 0,
            thumbBytes: thumbBytes.byteLength > 0 ? thumbBytes : null
          });
        } catch (_) {
          finish({
            durationSec: Number.isFinite(vid.duration) ? vid.duration : 0,
            width: vid.videoWidth || 0,
            height: vid.videoHeight || 0,
            thumbBytes: null
          });
        }
      };

      vid.onloadedmetadata = () => {
        const dur = Number.isFinite(vid.duration) ? vid.duration : 0;
        if (dur > 0.1) {
          try {
            vid.currentTime = Math.min(0.4, dur * 0.25);
          } catch (_) {
            vid.onloadeddata = captureFrame;
          }
        } else if (vid.readyState >= 2) {
          captureFrame();
        } else {
          vid.onloadeddata = captureFrame;
        }
      };

      vid.onseeked = captureFrame;

      vid.onerror = () => finish({ durationSec: 0, width: 0, height: 0, thumbBytes: null });
      vid.src = url;
    });
  }

  // --- Camera & Video Recording Logic ---
  async function populateCameraDeviceSelect() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.enumerateDevices) return;
    try {
      const devices = await navigator.mediaDevices.enumerateDevices();
      const cams = devices.filter((d) => d.kind === 'videoinput');
      const sel = $('cameraDeviceSelect');
      if (cams.length <= 1) {
        sel.classList.add('hidden');
        return;
      }
      clearElChildren(sel);
      cams.forEach((c, idx) => {
        const opt = document.createElement('option');
        opt.value = c.deviceId;
        opt.textContent = c.label || `Camera ${idx + 1}`;
        sel.appendChild(opt);
      });
      const currentTrack = cameraStream && cameraStream.getVideoTracks()[0];
      const activeId = currentTrack && currentTrack.getSettings ? currentTrack.getSettings().deviceId : '';
      if (activeId) {
        sel.value = activeId;
        selectedDeviceId = activeId;
      }
      sel.classList.remove('hidden');
    } catch (_) {}
  }

  function updateCaptureModeUI() {
    const isVid = captureMode === 'video';
    $('modePhotoBtn').classList.toggle('active', !isVid);
    $('modePhotoBtn').setAttribute('aria-selected', String(!isVid));
    $('modeVideoBtn').classList.toggle('active', isVid);
    $('modeVideoBtn').setAttribute('aria-selected', String(isVid));

    $('timerToggleBtn').classList.toggle('hidden', isVid);
    $('micToggleBtn').classList.toggle('hidden', !isVid);
    $('micToggleBtn').classList.toggle('muted-toggle', !micEnabled);
    $('micToggleBtn').textContent = micEnabled ? '🎤' : '🔇';

    const shutter = $('shutterBtn');
    shutter.classList.toggle('video-mode', isVid);
    shutter.classList.toggle('recording', isRecording);
    shutter.setAttribute('aria-label', isVid ? (isRecording ? 'Stop recording' : 'Start recording') : 'Take photo');

    $('recBadge').classList.toggle('hidden', !isRecording);
    $('pauseRecBtn').classList.toggle('hidden', !isRecording);
    $('flipCameraBtn').classList.toggle('hidden', isRecording);
    $('modePhotoBtn').disabled = isRecording;
    $('modeVideoBtn').disabled = isRecording;
    $('cameraDeviceSelect').disabled = isRecording;
  }

  async function startCamera() {
    $('cameraModal').classList.remove('hidden');
    $('cameraFallback').classList.add('hidden');
    $('shutterBtn').disabled = true;
    renderCameraAlbumDropdown();
    stopCameraStream();
    updateCaptureModeUI();

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      $('shutterBtn').disabled = false;
      $('cameraFallback').classList.remove('hidden');
      return;
    }

    const videoConstraint = selectedDeviceId
      ? { deviceId: { exact: selectedDeviceId }, width: { ideal: 1920 }, height: { ideal: 1080 } }
      : { facingMode, width: { ideal: 1920 }, height: { ideal: 1080 } };

    const wantAudio = captureMode === 'video' && micEnabled;

    try {
      cameraStream = await navigator.mediaDevices.getUserMedia({
        video: videoConstraint,
        audio: wantAudio
      });
    } catch (_) {
      if (wantAudio) {
        try {
          cameraStream = await navigator.mediaDevices.getUserMedia({
            video: videoConstraint,
            audio: false
          });
          micEnabled = false;
          updateCaptureModeUI();
          showToast('Microphone unavailable — recording video only');
        } catch (__) {
          selectedDeviceId = '';
          $('shutterBtn').disabled = false;
          $('cameraFallback').classList.remove('hidden');
          return;
        }
      } else {
        selectedDeviceId = '';
        $('shutterBtn').disabled = false;
        $('cameraFallback').classList.remove('hidden');
        return;
      }
    }

    const video = $('cameraVideo');
    video.srcObject = cameraStream;
    $('shutterBtn').disabled = false;

    const track = cameraStream.getVideoTracks()[0];
    const caps = track && track.getCapabilities ? track.getCapabilities() : {};
    $('torchToggleBtn').classList.toggle('hidden', !caps.torch);
    torchOn = false;
    digitalZoom = 1;
    $('cameraZoomRange').value = '1';
    $('zoomLabel').textContent = '1.0x';

    const settings = track && track.getSettings ? track.getSettings() : {};
    const mirror = settings.facingMode ? settings.facingMode === 'user' : facingMode === 'user';
    video.style.transform = mirror ? 'scaleX(-1)' : 'scaleX(1)';
    await populateCameraDeviceSelect();
  }

  function stopCameraStream() {
    if (cameraStream) {
      cameraStream.getTracks().forEach((t) => t.stop());
      cameraStream = null;
    }
    const video = $('cameraVideo');
    if (video) video.srcObject = null;
  }

  function chooseSupportedVideoMimeType() {
    if (typeof MediaRecorder === 'undefined') return '';
    const candidates = [
      'video/mp4;codecs=avc1.42E01E,mp4a.40.2',
      'video/mp4',
      'video/webm;codecs=vp9,opus',
      'video/webm;codecs=vp8,opus',
      'video/webm;codecs=h264,opus',
      'video/webm'
    ];
    for (const mime of candidates) {
      if (MediaRecorder.isTypeSupported(mime)) return mime;
    }
    return '';
  }

  function capturePosterFrameFromPreview() {
    const video = $('cameraVideo');
    if (!video || !video.videoWidth || !video.videoHeight) return Promise.resolve(null);
    const canvas = $('captureCanvas');
    const maxDim = 420;
    let w = video.videoWidth;
    let h = video.videoHeight;
    if (w > maxDim || h > maxDim) {
      if (w > h) {
        h = Math.max(1, Math.round((h * maxDim) / w));
        w = maxDim;
      } else {
        w = Math.max(1, Math.round((w * maxDim) / h));
        h = maxDim;
      }
    }
    canvas.width = w;
    canvas.height = h;
    canvas.getContext('2d').drawImage(video, 0, 0, w, h);
    return canvasToJpegBytes(canvas, 0.8);
  }

  async function captureFrameNow() {
    const video = $('cameraVideo');
    if (!video.videoWidth) {
      showToast('Camera not ready yet');
      return;
    }

    const canvas = $('captureCanvas');
    const vw = video.videoWidth;
    const vh = video.videoHeight;
    const cropW = Math.round(vw / digitalZoom);
    const cropH = Math.round(vh / digitalZoom);
    const sx = Math.round((vw - cropW) / 2);
    const sy = Math.round((vh - cropH) / 2);

    canvas.width = cropW;
    canvas.height = cropH;
    const ctx = canvas.getContext('2d');
    const track = cameraStream && cameraStream.getVideoTracks()[0];
    const settings = track && track.getSettings ? track.getSettings() : {};
    const mirror = settings.facingMode ? settings.facingMode === 'user' : facingMode === 'user';
    if (mirror) {
      ctx.translate(cropW, 0);
      ctx.scale(-1, 1);
    }
    ctx.drawImage(video, sx, sy, cropW, cropH, 0, 0, cropW, cropH);

    const flash = $('flashOverlay');
    flash.classList.remove('active');
    void flash.offsetWidth;
    flash.classList.add('active');

    const bytes = await canvasToJpegBytes(canvas, 0.9);
    const thumbBytes = await makeImageThumbnailBytes(canvas, 420).catch(() => null);

    const targetAlbum = $('cameraAlbumSelect').value || null;
    await saveMediaItemToVault({
      dataBytes: bytes,
      thumbBytes,
      mediaType: 'photo',
      mimeType: 'image/jpeg',
      width: cropW,
      height: cropH,
      source: 'camera',
      albumId: targetAlbum
    });
    await renderGallery();
    showToast('Photo encrypted & saved to vault');
  }

  function updateRecordingTimerDisplay() {
    if (!isRecording) return;
    const pausedSoFar = recPausedTotalMs + (isPaused ? (Date.now() - recPauseStartedAt) : 0);
    const elapsedSec = Math.max(0, (Date.now() - recStartTs - pausedSoFar) / 1000);
    $('recTimerText').textContent = (isPaused ? 'PAUSED ' : '') + formatDuration(elapsedSec);
  }

  async function startVideoRecording() {
    if (!cameraStream || typeof MediaRecorder === 'undefined') {
      showToast('Video recording is not supported in this browser');
      return;
    }

    fallbackPosterBytes = await capturePosterFrameFromPreview();
    recordedChunks = [];
    const mimeType = chooseSupportedVideoMimeType();
    try {
      mediaRecorder = mimeType
        ? new MediaRecorder(cameraStream, { mimeType })
        : new MediaRecorder(cameraStream);
    } catch (_) {
      mediaRecorder = new MediaRecorder(cameraStream);
    }

    const targetAlbum = $('cameraAlbumSelect').value || null;
    let abortSave = false;

    mediaRecorder.ondataavailable = (e) => {
      if (e.data && e.data.size > 0) recordedChunks.push(e.data);
    };

    mediaRecorder.onstop = async () => {
      clearInterval(recTimerInterval);
      recTimerInterval = null;
      const pausedTotal = recPausedTotalMs + (isPaused ? (Date.now() - recPauseStartedAt) : 0);
      const elapsedSec = Math.max(1, (Date.now() - recStartTs - pausedTotal) / 1000);
      isRecording = false;
      isPaused = false;
      $('pauseRecBtn').textContent = '❚❚';
      updateCaptureModeUI();

      if (abortSave || !recordedChunks.length || isLocked) {
        recordedChunks = [];
        fallbackPosterBytes = null;
        return;
      }

      const finalMime = (mediaRecorder && mediaRecorder.mimeType) || mimeType || 'video/webm';
      const blob = new Blob(recordedChunks, { type: finalMime });
      recordedChunks = [];

      const rawBytes = new Uint8Array(await blob.arrayBuffer());
      const meta = await extractVideoMetadataAndThumb(blob);
      const poster = meta.thumbBytes || fallbackPosterBytes;
      fallbackPosterBytes = null;

      await saveMediaItemToVault({
        dataBytes: rawBytes,
        thumbBytes: poster,
        mediaType: 'video',
        mimeType: finalMime.split(';')[0] || 'video/webm',
        durationSec: meta.durationSec > 0 ? meta.durationSec : elapsedSec,
        width: meta.width,
        height: meta.height,
        source: 'camera',
        albumId: targetAlbum
      });
      await renderGallery();
      showToast('Video encrypted & saved to vault');
    };

    mediaRecorder._abort = () => { abortSave = true; };

    recStartTs = Date.now();
    recPausedTotalMs = 0;
    recPauseStartedAt = 0;
    isRecording = true;
    isPaused = false;
    $('pauseRecBtn').textContent = '❚❚';
    updateCaptureModeUI();
    updateRecordingTimerDisplay();
    recTimerInterval = setInterval(updateRecordingTimerDisplay, 250);
    mediaRecorder.start(1000);
  }

  function stopVideoRecording(abort = false) {
    if (!mediaRecorder || mediaRecorder.state === 'inactive') {
      isRecording = false;
      isPaused = false;
      clearInterval(recTimerInterval);
      updateCaptureModeUI();
      return;
    }
    if (abort && mediaRecorder._abort) mediaRecorder._abort();
    try {
      mediaRecorder.stop();
    } catch (_) {
      isRecording = false;
      isPaused = false;
      clearInterval(recTimerInterval);
      updateCaptureModeUI();
    }
  }

  // --- Import Files (Images + Videos) ---
  async function handleImportedFiles(fileList) {
    const files = Array.from(fileList || []).filter((f) =>
      f.type.startsWith('image/') || f.type.startsWith('video/')
    );
    if (!files.length) {
      showToast('Select photo or video files');
      return;
    }
    let photoCount = 0;
    let videoCount = 0;
    for (const file of files) {
      if (file.type.startsWith('image/')) {
        const res = await compressImageToJpegAndThumb(file);
        await saveMediaItemToVault({
          dataBytes: res.fullBytes,
          thumbBytes: res.thumbBytes,
          mediaType: 'photo',
          mimeType: 'image/jpeg',
          width: res.width,
          height: res.height,
          source: 'imported',
          albumId: activeAlbumId
        });
        photoCount++;
      } else if (file.type.startsWith('video/')) {
        const rawBytes = new Uint8Array(await file.arrayBuffer());
        const meta = await extractVideoMetadataAndThumb(file);
        await saveMediaItemToVault({
          dataBytes: rawBytes,
          thumbBytes: meta.thumbBytes,
          mediaType: 'video',
          mimeType: file.type || 'video/mp4',
          durationSec: meta.durationSec,
          width: meta.width,
          height: meta.height,
          source: 'imported',
          albumId: activeAlbumId
        });
        videoCount++;
      }
    }
    await renderGallery();
    const msgParts = [];
    if (photoCount) msgParts.push(`${photoCount} photo${photoCount > 1 ? 's' : ''}`);
    if (videoCount) msgParts.push(`${videoCount} video${videoCount > 1 ? 's' : ''}`);
    showToast(`Encrypted & imported ${msgParts.join(' & ')}`);
  }

  function compressImageToJpegAndThumb(file) {
    return new Promise((resolve) => {
      const url = URL.createObjectURL(file);
      const img = new Image();
      img.onload = async () => {
        URL.revokeObjectURL(url);
        const maxDim = 2048;
        let { width, height } = img;
        if (width > maxDim || height > maxDim) {
          if (width > height) {
            height = Math.max(1, Math.round((height * maxDim) / width));
            width = maxDim;
          } else {
            width = Math.max(1, Math.round((width * maxDim) / height));
            height = maxDim;
          }
        }
        const c = document.createElement('canvas');
        c.width = width;
        c.height = height;
        c.getContext('2d').drawImage(img, 0, 0, width, height);
        const fullBytes = await canvasToJpegBytes(c, 0.88);
        const thumbBytes = await makeImageThumbnailBytes(img, 420).catch(() => null);
        resolve({ fullBytes, thumbBytes, width, height });
      };
      img.onerror = async () => {
        URL.revokeObjectURL(url);
        const raw = new Uint8Array(await file.arrayBuffer());
        resolve({ fullBytes: raw, thumbBytes: null, width: 0, height: 0 });
      };
      img.src = url;
    });
  }

  // --- Viewer Lightbox (Photo + Video) ---
  function stopViewerMediaPlayback() {
    const vid = $('viewerVideo');
    if (vid) {
      try { vid.pause(); } catch (_) {}
      vid.removeAttribute('src');
      vid.load();
    }
    $('viewerImg').src = '';
  }

  async function openViewer(index) {
    viewerIndex = index;
    await updateViewer();
    $('viewerModal').classList.remove('hidden');
  }

  async function updateViewer() {
    const p = filteredPhotos[viewerIndex];
    if (!p) return;
    const img = $('viewerImg');
    const vid = $('viewerVideo');

    stopViewerMediaPlayback();
    img.classList.remove('zoomed');

    const url = await decryptItemToObjectUrl(p);
    const mType = getItemMediaType(p);

    if (mType === 'video') {
      img.classList.add('hidden');
      vid.classList.remove('hidden');
      vid.src = url;
    } else {
      vid.classList.add('hidden');
      img.classList.remove('hidden');
      img.src = url;
    }

    $('viewerDate').textContent = formatDate(p.createdAt);
    const alb = albums.find((a) => a.id === p.albumId);
    const srcLabel = p.source === 'camera' ? 'Camera' : 'Imported';
    const typeLabel = mType === 'video'
      ? `Video${p.durationSec ? ` (${formatDuration(p.durationSec)})` : ''}`
      : 'Photo';
    $('viewerMeta').textContent = `${srcLabel} ${typeLabel} • ${alb ? alb.name : 'Vault Root'} • ${formatBytes(p.size)}`;
    $('viewerNoteInput').value = p.note || '';
    $('viewerFavBtn').textContent = p.favorite ? '♥' : '♡';
    $('viewerFavBtn').style.color = p.favorite ? 'var(--danger)' : 'var(--text)';
  }

  // --- Lock Screen & Auto-Lock ---
  function updatePinDots() {
    const meta = getPinMeta();
    const targetLen = (meta && meta.length) ? meta.length : 4;
    const container = $('pinDots');
    if (container.children.length !== targetLen) {
      clearElChildren(container);
      for (let i = 0; i < targetLen; i++) {
        const dot = document.createElement('div');
        dot.className = 'pin-dot';
        container.appendChild(dot);
      }
    }
    const dots = container.children;
    for (let i = 0; i < dots.length; i++) {
      dots[i].classList.toggle('filled', i < enteredPin.length);
    }
  }

  async function handlePinDigitInput(digit) {
    const meta = getPinMeta();
    const targetLen = (meta && meta.length) ? meta.length : 4;
    if (Date.now() < lockUntilTs || enteredPin.length >= targetLen) return;
    enteredPin += digit;
    updatePinDots();

    if (enteredPin.length === targetLen) {
      const ok = await unlockMasterKeyWithPin(enteredPin);
      if (ok) {
        await completeUnlock();
        return;
      }
      failedAttempts++;
      if (failedAttempts >= 5) {
        lockUntilTs = Date.now() + 30000;
        $('lockSubtitle').textContent = 'Too many attempts. Wait 30s.';
      } else {
        $('lockSubtitle').textContent = `Incorrect PIN (${5 - failedAttempts} left)`;
      }
      $('lockSubtitle').classList.add('error');
      enteredPin = '';
      setTimeout(updatePinDots, 260);
    }
  }

  function showLockScreen(reason = 'Enter your PIN to decrypt vault') {
    if (!getPinMeta()) return;
    isLocked = true;
    masterKey = null;
    if (isRecording) stopVideoRecording(true);
    stopCameraStream();
    stopViewerMediaPlayback();
    clearDecryptedMemoryCache();
    clearElChildren($('photoGrid'));
    $('cameraModal').classList.add('hidden');
    $('viewerModal').classList.add('hidden');
    $('settingsModal').classList.add('hidden');
    $('setupScreen').classList.add('hidden');

    enteredPin = '';
    updatePinDots();
    const sub = $('lockSubtitle');
    sub.textContent = reason;
    sub.classList.remove('error');

    const bioAvailable = Boolean(getSettings().biometricEnabled && safeLS.get(LS_BIO_CRED));
    $('biometricUnlockBtn').classList.toggle('hidden', !bioAvailable);
    $('pinClearBtn').classList.toggle('hidden', bioAvailable);
    $('lockScreen').classList.remove('hidden');
  }

  async function completeUnlock() {
    isLocked = false;
    failedAttempts = 0;
    $('lockScreen').classList.add('hidden');
    $('setupScreen').classList.add('hidden');
    enteredPin = '';
    albums = await idbGetAll(STORE_ALBUMS);
    photos = await idbGetAll(STORE_PHOTOS);
    updateHeaderSecurityState();
    renderAlbumControls();
    await renderGallery();
  }

  // --- Settings UI ---
  function refreshSettingsModal() {
    const meta = getPinMeta();
    const settings = getSettings();
    updateHeaderSecurityState();
    $('removePinBtn').classList.toggle('hidden', !meta);
    $('pinStatusText').textContent = meta
      ? 'PIN lock active (PBKDF2-SHA256 + AES-GCM key wrap)'
      : 'No PIN set (anyone opening the app can access this vault)';

    $('autoLockSelect').value = String(settings.autoLockSeconds);
    $('toggleBioBtn').textContent = settings.biometricEnabled ? 'Disable' : 'Enable';
    $('bioStatusText').textContent = settings.biometricEnabled
      ? 'Biometric WebAuthn unlock enabled.'
      : 'Set a PIN first, then enable fingerprint/face unlock or Windows Hello over HTTPS/localhost.';

    const list = $('settingsAlbumList');
    clearElChildren(list);
    if (!albums.length) {
      const p = document.createElement('p');
      p.style.cssText = 'margin:0;font-size:12px;color:var(--muted)';
      p.textContent = 'No custom albums yet.';
      list.appendChild(p);
    } else {
      albums.forEach((a) => {
        const row = document.createElement('div');
        row.className = 'album-list-item';
        const span = document.createElement('span');
        span.textContent = `📁 ${a.name}`;
        const del = document.createElement('button');
        del.type = 'button';
        del.className = 'btn-danger';
        del.style.padding = '5px 10px';
        del.textContent = 'Delete';
        del.onclick = async () => {
          await idbDelete(STORE_ALBUMS, a.id);
          albums = albums.filter((x) => x.id !== a.id);
          for (const p of photos) {
            if (p.albumId === a.id) {
              p.albumId = null;
              await idbPut(STORE_PHOTOS, p);
            }
          }
          if (activeAlbumId === a.id) activeAlbumId = null;
          refreshSettingsModal();
          renderAlbumControls();
          renderGallery();
        };
        row.append(span, del);
        list.appendChild(row);
      });
    }
  }

  // --- Password-Encrypted Cross-Device Backup (.cloak v2 binary + v1 JSON compat) ---
  async function exportEncryptedBackup(password) {
    const salt = crypto.getRandomValues(new Uint8Array(16));
    const backupKey = await deriveAesKeyFromSecret(password, salt, 65536);

    const manifestItems = photos.map((p) => ({
      id: p.id,
      createdAt: p.createdAt,
      albumId: p.albumId || null,
      source: p.source || 'camera',
      favorite: Boolean(p.favorite),
      note: p.note || '',
      mediaType: getItemMediaType(p),
      mimeType: getItemMimeType(p),
      durationSec: p.durationSec || 0,
      width: p.width || 0,
      height: p.height || 0,
      size: p.size || 0
    }));

    const manifestJson = new TextEncoder().encode(JSON.stringify({
      app: 'CloakLens',
      version: 2,
      exportedAt: Date.now(),
      albums,
      items: manifestItems
    }));

    const manifestIv = crypto.getRandomValues(new Uint8Array(12));
    const manifestCipher = new Uint8Array(
      await crypto.subtle.encrypt({ name: 'AES-GCM', iv: manifestIv }, backupKey, manifestJson)
    );

    const parts = [
      CLOAK2_MAGIC,
      salt,
      manifestIv,
      uint32ToBytesBE(manifestCipher.byteLength),
      manifestCipher
    ];

    for (const p of photos) {
      const thumbBytes = await decryptThumbBytes(p);
      if (thumbBytes && thumbBytes.byteLength > 0) {
        const tIv = crypto.getRandomValues(new Uint8Array(12));
        const tCipher = new Uint8Array(
          await crypto.subtle.encrypt({ name: 'AES-GCM', iv: tIv }, backupKey, thumbBytes)
        );
        parts.push(tIv, uint32ToBytesBE(tCipher.byteLength), tCipher);
      } else {
        parts.push(new Uint8Array(12), uint32ToBytesBE(0));
      }

      const rawBytes = await decryptRawBytes(p);
      const mIv = crypto.getRandomValues(new Uint8Array(12));
      const mCipher = new Uint8Array(
        await crypto.subtle.encrypt({ name: 'AES-GCM', iv: mIv }, backupKey, rawBytes)
      );
      parts.push(mIv, uint32ToBytesBE(mCipher.byteLength), mCipher);
    }

    const blob = new Blob(parts, { type: 'application/octet-stream' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `cloaklens_backup_${new Date().toISOString().slice(0, 10)}.cloak`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    showToast('Encrypted .cloak backup exported');
  }

  async function restoreEncryptedBackup(file, password) {
    const headerSlice = new Uint8Array(await file.slice(0, 6).arrayBuffer());
    const isV2 = headerSlice.length === 6 && headerSlice.every((b, i) => b === CLOAK2_MAGIC[i]);

    if (isV2) {
      let offset = 6;
      const readSlice = async (len) => {
        const buf = await file.slice(offset, offset + len).arrayBuffer();
        offset += len;
        return new Uint8Array(buf);
      };

      const salt = await readSlice(16);
      const manifestIv = await readSlice(12);
      const manifestLen = bytesToUint32BE(await readSlice(4));
      const manifestCipher = await readSlice(manifestLen);

      const backupKey = await deriveAesKeyFromSecret(password, salt, 65536);
      const manifestPlain = await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv: manifestIv },
        backupKey,
        manifestCipher
      );
      const manifest = JSON.parse(new TextDecoder().decode(manifestPlain));

      for (const a of (manifest.albums || [])) {
        if (!albums.some((x) => x.id === a.id)) {
          await idbPut(STORE_ALBUMS, a);
          albums.push(a);
        }
      }

      let restored = 0;
      for (const meta of (manifest.items || [])) {
        const tIv = await readSlice(12);
        const tLen = bytesToUint32BE(await readSlice(4));
        const tCipher = tLen > 0 ? await readSlice(tLen) : null;

        const mIv = await readSlice(12);
        const mLen = bytesToUint32BE(await readSlice(4));
        const mCipher = await readSlice(mLen);

        if (photos.some((x) => x.id === meta.id)) continue;

        let thumbPlain = null;
        if (tCipher && tCipher.byteLength > 0) {
          thumbPlain = new Uint8Array(
            await crypto.subtle.decrypt({ name: 'AES-GCM', iv: tIv }, backupKey, tCipher)
          );
        }
        const mediaPlain = new Uint8Array(
          await crypto.subtle.decrypt({ name: 'AES-GCM', iv: mIv }, backupKey, mCipher)
        );

        await saveMediaItemToVault({
          id: meta.id,
          createdAt: meta.createdAt || Date.now(),
          favorite: Boolean(meta.favorite),
          note: meta.note || '',
          dataBytes: mediaPlain,
          thumbBytes: thumbPlain,
          mediaType: meta.mediaType === 'video' ? 'video' : 'photo',
          mimeType: meta.mimeType || (meta.mediaType === 'video' ? 'video/mp4' : 'image/jpeg'),
          durationSec: meta.durationSec || 0,
          width: meta.width || 0,
          height: meta.height || 0,
          source: meta.source || 'imported',
          albumId: meta.albumId || null
        });
        restored++;
      }

      renderAlbumControls();
      await renderGallery();
      showToast(`Restored ${restored} encrypted item(s)`);
      return;
    }

    // Legacy v1 JSON envelope fallback
    const text = await file.text();
    const env = JSON.parse(text);
    if (env.format !== 'cloaklens-enc-v1') throw new Error('Unsupported format');
    const salt = bytesFromB64(env.salt);
    const iv = bytesFromB64(env.iv);
    const ciphertext = bytesFromB64(env.data);
    const key = await deriveAesKeyFromSecret(password, salt, 65536);
    const plainBuf = await crypto.subtle.decrypt({ name: 'AES-GCM', iv }, key, ciphertext);
    const data = JSON.parse(new TextDecoder().decode(plainBuf));

    for (const a of (data.albums || [])) {
      if (!albums.some((x) => x.id === a.id)) {
        await idbPut(STORE_ALBUMS, a);
        albums.push(a);
      }
    }

    let restored = 0;
    for (const p of (data.photos || [])) {
      if (photos.some((x) => x.id === p.id)) continue;
      const jpegBytes = bytesFromB64(p.jpegBase64);
      const enc = await encryptBlobBytes(jpegBytes);
      const item = {
        id: p.id,
        createdAt: p.createdAt,
        albumId: p.albumId || null,
        source: p.source || 'imported',
        mediaType: 'photo',
        mimeType: 'image/jpeg',
        durationSec: 0,
        favorite: Boolean(p.favorite),
        note: p.note || '',
        size: jpegBytes.byteLength,
        encrypted: enc.encrypted,
        iv: enc.iv,
        cipherData: enc.buffer,
        thumbEncrypted: false,
        thumbIv: null,
        thumbData: null
      };
      await idbPut(STORE_PHOTOS, item);
      photos.push(item);
      restored++;
    }
    renderAlbumControls();
    await renderGallery();
    showToast(`Restored ${restored} encrypted item(s)`);
  }

  // --- Wire Events ---
  function wireEvents() {
    // First-run PIN Onboarding
    $('setupSavePinBtn').addEventListener('click', async () => {
      const p1 = $('setupPinInput').value.trim();
      const p2 = $('setupPinConfirmInput').value.trim();
      const errEl = $('setupErrorText');
      if (!/^\d{4,6}$/.test(p1)) {
        errEl.textContent = 'PIN must be 4 to 6 digits.';
        errEl.classList.remove('hidden');
        return;
      }
      if (p1 !== p2) {
        errEl.textContent = 'PINs do not match.';
        errEl.classList.remove('hidden');
        return;
      }
      errEl.classList.add('hidden');
      await enableOrUpdatePin(p1);
      $('setupPinInput').value = '';
      $('setupPinConfirmInput').value = '';
      await completeUnlock();
      showToast('Vault protected with your personal PIN');
    });

    $('setupSkipBtn').addEventListener('click', async () => {
      safeLS.set(LS_ONBOARDED, '1');
      masterKey = await ensureUnlockedMasterKeyWithoutPin();
      await completeUnlock();
    });

    $('setupPinConfirmInput').addEventListener('keydown', (e) => {
      if (e.key === 'Enter') $('setupSavePinBtn').click();
    });

    $('setPinPromptBtn').addEventListener('click', () => {
      refreshSettingsModal();
      $('settingsModal').classList.remove('hidden');
      setTimeout(() => $('newPinInput').focus(), 60);
    });

    // Filter chips
    document.querySelectorAll('#filterRow .chip[data-filter]').forEach((btn) => {
      btn.addEventListener('click', () => {
        currentFilter = btn.dataset.filter;
        document.querySelectorAll('#filterRow .chip[data-filter]').forEach((b) => b.classList.remove('active'));
        btn.classList.add('active');
        renderGallery();
      });
    });

    $('searchInput').addEventListener('input', (e) => {
      searchQuery = e.target.value.trim();
      renderGallery();
    });

    $('toggleSelectModeBtn').addEventListener('click', () => {
      selectionMode = !selectionMode;
      if (!selectionMode) selectedIds.clear();
      updateSelectionHeader();
      renderGallery();
    });

    $('clearSelectionBtn').addEventListener('click', () => {
      selectionMode = false;
      selectedIds.clear();
      updateSelectionHeader();
      renderGallery();
    });

    $('batchFavBtn').addEventListener('click', async () => {
      for (const p of photos) {
        if (selectedIds.has(p.id)) {
          p.favorite = true;
          await idbPut(STORE_PHOTOS, p);
        }
      }
      selectionMode = false;
      selectedIds.clear();
      updateSelectionHeader();
      renderGallery();
      showToast('Marked as favorites');
    });

    $('batchMoveBtn').addEventListener('click', async () => {
      const options = [{ value: '', label: 'Vault Root' }, ...albums.map((a) => ({ value: a.id, label: a.name }))];
      const target = await openDialog({ title: 'Move Selected Items', message: 'Choose destination album:', mode: 'select', options });
      if (target === null) return;
      for (const p of photos) {
        if (selectedIds.has(p.id)) {
          p.albumId = target || null;
          await idbPut(STORE_PHOTOS, p);
        }
      }
      selectionMode = false;
      selectedIds.clear();
      updateSelectionHeader();
      renderGallery();
      showToast('Moved items');
    });

    $('batchDeleteBtn').addEventListener('click', async () => {
      const ok = await openDialog({
        title: `Delete ${selectedIds.size} Item(s)?`,
        message: 'Selected photos/videos will be permanently wiped from encrypted storage.'
      });
      if (!ok) return;
      for (const id of selectedIds) {
        await idbDelete(STORE_PHOTOS, id);
        revokeItemCachedUrls(id);
      }
      photos = photos.filter((p) => !selectedIds.has(p.id));
      selectionMode = false;
      selectedIds.clear();
      updateSelectionHeader();
      renderGallery();
      showToast('Items deleted');
    });

    // Camera & Mode Switchers
    $('openCameraBtn').addEventListener('click', startCamera);
    $('emptyCameraBtn').addEventListener('click', startCamera);
    $('retryCameraBtn').addEventListener('click', startCamera);
    $('closeCameraBtn').addEventListener('click', () => {
      if (isRecording) {
        stopVideoRecording(false);
      }
      stopCameraStream();
      $('cameraModal').classList.add('hidden');
    });

    $('modePhotoBtn').addEventListener('click', () => {
      if (isRecording || captureMode === 'photo') return;
      captureMode = 'photo';
      startCamera();
    });

    $('modeVideoBtn').addEventListener('click', () => {
      if (isRecording || captureMode === 'video') return;
      captureMode = 'video';
      startCamera();
    });

    $('micToggleBtn').addEventListener('click', () => {
      if (isRecording) return;
      micEnabled = !micEnabled;
      updateCaptureModeUI();
      startCamera();
    });

    $('cameraDeviceSelect').addEventListener('change', (e) => {
      if (isRecording) return;
      selectedDeviceId = e.target.value;
      startCamera();
    });

    $('flipCameraBtn').addEventListener('click', () => {
      if (isRecording) return;
      selectedDeviceId = '';
      facingMode = facingMode === 'environment' ? 'user' : 'environment';
      startCamera();
    });

    $('gridToggleBtn').addEventListener('click', () => {
      const hidden = $('cameraGridOverlay').classList.toggle('hidden');
      $('gridToggleBtn').classList.toggle('active-toggle', !hidden);
    });

    $('timerToggleBtn').addEventListener('click', () => {
      timerSeconds = timerSeconds === 0 ? 3 : timerSeconds === 3 ? 5 : 0;
      $('timerToggleBtn').textContent = timerSeconds ? `⏱ ${timerSeconds}s` : '⏱ Off';
    });

    $('torchToggleBtn').addEventListener('click', async () => {
      if (!cameraStream) return;
      const track = cameraStream.getVideoTracks()[0];
      if (!track) return;
      torchOn = !torchOn;
      try {
        await track.applyConstraints({ advanced: [{ torch: torchOn }] });
        $('torchToggleBtn').classList.toggle('active-toggle', torchOn);
      } catch (_) {
        torchOn = false;
        $('torchToggleBtn').classList.remove('active-toggle');
      }
    });

    $('cameraZoomRange').addEventListener('input', (e) => {
      digitalZoom = parseFloat(e.target.value) || 1;
      $('zoomLabel').textContent = digitalZoom.toFixed(1) + 'x';
      const track = cameraStream && cameraStream.getVideoTracks()[0];
      const settings = track && track.getSettings ? track.getSettings() : {};
      const mirror = (settings.facingMode ? settings.facingMode === 'user' : facingMode === 'user') ? 'scaleX(-1) ' : '';
      $('cameraVideo').style.transform = `${mirror}scale(${digitalZoom})`;
    });

    $('pauseRecBtn').addEventListener('click', () => {
      if (!isRecording || !mediaRecorder) return;
      if (mediaRecorder.state === 'recording' && mediaRecorder.pause) {
        mediaRecorder.pause();
        isPaused = true;
        recPauseStartedAt = Date.now();
        $('pauseRecBtn').textContent = '▶';
        updateRecordingTimerDisplay();
      } else if (mediaRecorder.state === 'paused' && mediaRecorder.resume) {
        mediaRecorder.resume();
        recPausedTotalMs += Date.now() - recPauseStartedAt;
        isPaused = false;
        $('pauseRecBtn').textContent = '❚❚';
        updateRecordingTimerDisplay();
      }
    });

    $('shutterBtn').addEventListener('click', async () => {
      if (captureMode === 'video') {
        if (isRecording) {
          stopVideoRecording(false);
        } else {
          await startVideoRecording();
        }
        return;
      }

      if (timerSeconds === 0) {
        await captureFrameNow();
        return;
      }
      const cd = $('countdownDisplay');
      cd.classList.remove('hidden');
      for (let t = timerSeconds; t >= 1; t--) {
        cd.textContent = String(t);
        await new Promise((r) => setTimeout(r, 1000));
      }
      cd.classList.add('hidden');
      await captureFrameNow();
    });

    $('lastThumbPreview').addEventListener('click', () => {
      if (!photos.length || isRecording) return;
      stopCameraStream();
      $('cameraModal').classList.add('hidden');
      filteredPhotos = [...photos];
      openViewer(0);
    });

    $('importFilesBtn').addEventListener('click', () => $('fileImportInput').click());
    $('emptyImportBtn').addEventListener('click', () => $('fileImportInput').click());
    $('fallbackImportBtn').addEventListener('click', () => $('fileImportInput').click());
    $('fileImportInput').addEventListener('change', async (e) => {
      await handleImportedFiles(e.target.files);
      e.target.value = '';
    });

    // Desktop Drag & Drop
    let dragCounter = 0;
    window.addEventListener('dragenter', (e) => {
      if (isLocked || !$('setupScreen').classList.contains('hidden')) return;
      if (!e.dataTransfer || !Array.from(e.dataTransfer.types).includes('Files')) return;
      e.preventDefault();
      dragCounter++;
      $('dropOverlay').classList.remove('hidden');
    });
    window.addEventListener('dragover', (e) => {
      if (isLocked || !$('setupScreen').classList.contains('hidden')) return;
      if (!e.dataTransfer || !Array.from(e.dataTransfer.types).includes('Files')) return;
      e.preventDefault();
    });
    window.addEventListener('dragleave', () => {
      dragCounter = Math.max(0, dragCounter - 1);
      if (dragCounter === 0) $('dropOverlay').classList.add('hidden');
    });
    window.addEventListener('drop', async (e) => {
      e.preventDefault();
      dragCounter = 0;
      $('dropOverlay').classList.add('hidden');
      if (isLocked || !$('setupScreen').classList.contains('hidden')) return;
      if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length) {
        await handleImportedFiles(e.dataTransfer.files);
      }
    });

    // Viewer
    $('closeViewerBtn').addEventListener('click', () => {
      stopViewerMediaPlayback();
      $('viewerModal').classList.add('hidden');
    });
    $('viewerImg').addEventListener('click', () => $('viewerImg').classList.toggle('zoomed'));
    $('prevPhotoBtn').addEventListener('click', () => {
      if (viewerIndex > 0) {
        viewerIndex--;
        updateViewer();
      }
    });
    $('nextPhotoBtn').addEventListener('click', () => {
      if (viewerIndex < filteredPhotos.length - 1) {
        viewerIndex++;
        updateViewer();
      }
    });
    $('viewerFavBtn').addEventListener('click', async () => {
      const p = filteredPhotos[viewerIndex];
      if (!p) return;
      p.favorite = !p.favorite;
      await idbPut(STORE_PHOTOS, p);
      await updateViewer();
      await renderGallery();
    });
    $('viewerMoveBtn').addEventListener('click', async () => {
      const p = filteredPhotos[viewerIndex];
      if (!p) return;
      const options = [{ value: '', label: 'Vault Root' }, ...albums.map((a) => ({ value: a.id, label: a.name }))];
      const target = await openDialog({ title: 'Move to Album', message: 'Select album:', mode: 'select', options });
      if (target === null) return;
      p.albumId = target || null;
      await idbPut(STORE_PHOTOS, p);
      await updateViewer();
      await renderGallery();
      showToast('Moved to album');
    });
    $('saveNoteBtn').addEventListener('click', async () => {
      const p = filteredPhotos[viewerIndex];
      if (!p) return;
      p.note = $('viewerNoteInput').value.trim();
      await idbPut(STORE_PHOTOS, p);
      await renderGallery();
      showToast('Note saved');
    });
    $('viewerDownloadBtn').addEventListener('click', async () => {
      const p = filteredPhotos[viewerIndex];
      if (!p) return;
      const mType = getItemMediaType(p);
      const ext = extensionFromMime(getItemMimeType(p), mType);
      const ok = await openDialog({
        title: `Save ${mType === 'video' ? 'Video' : 'Photo'} Copy to Device?`,
        message: 'This exports a decrypted copy to your Downloads/Gallery folder.'
      });
      if (!ok) return;
      const url = await decryptItemToObjectUrl(p);
      const a = document.createElement('a');
      a.href = url;
      a.download = `cloaklens_${p.createdAt}.${ext}`;
      a.click();
    });
    $('viewerDeleteBtn').addEventListener('click', async () => {
      const p = filteredPhotos[viewerIndex];
      if (!p) return;
      const ok = await openDialog({
        title: 'Delete Item Permanently?',
        message: 'Erase this encrypted photo/video from CloakLens?'
      });
      if (!ok) return;
      stopViewerMediaPlayback();
      await idbDelete(STORE_PHOTOS, p.id);
      revokeItemCachedUrls(p.id);
      photos = photos.filter((x) => x.id !== p.id);
      $('viewerModal').classList.add('hidden');
      await renderGallery();
      showToast('Deleted from vault');
    });

    // Lock screen keypad
    document.querySelectorAll('.pin-key[data-digit]').forEach((btn) => {
      btn.addEventListener('click', () => handlePinDigitInput(btn.dataset.digit));
    });

    $('pinClearBtn').addEventListener('click', () => {
      enteredPin = '';
      updatePinDots();
    });

    $('pinBackBtn').addEventListener('click', () => {
      enteredPin = enteredPin.slice(0, -1);
      updatePinDots();
    });

    $('biometricUnlockBtn').addEventListener('click', async () => {
      try {
        const ok = await unlockWithBiometric();
        if (ok) await completeUnlock();
        else showToast('Biometric verification failed');
      } catch (err) {
        showToast(err.message || 'Biometric unavailable');
      }
    });

    $('lockNowBtn').addEventListener('click', () => showLockScreen());

    // Keyboard shortcuts (Laptop / External Keyboard)
    document.addEventListener('keydown', (e) => {
      if (!$('lockScreen').classList.contains('hidden')) {
        if (/^\d$/.test(e.key)) {
          e.preventDefault();
          handlePinDigitInput(e.key);
        } else if (e.key === 'Backspace') {
          e.preventDefault();
          enteredPin = enteredPin.slice(0, -1);
          updatePinDots();
        } else if (e.key === 'Escape') {
          enteredPin = '';
          updatePinDots();
        }
        return;
      }

      if (isLocked || !$('setupScreen').classList.contains('hidden')) return;

      const tag = e.target && e.target.tagName;
      const inInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';

      if (e.key === 'Escape') {
        if (!$('dialogModal').classList.contains('hidden')) {
          $('dialogCancelBtn').click();
        } else if (!$('settingsModal').classList.contains('hidden')) {
          $('settingsModal').classList.add('hidden');
        } else if (!$('viewerModal').classList.contains('hidden')) {
          $('closeViewerBtn').click();
        } else if (!$('cameraModal').classList.contains('hidden') && !isRecording) {
          $('closeCameraBtn').click();
        }
        return;
      }

      if (inInput) return;

      if (!$('viewerModal').classList.contains('hidden')) {
        if (e.key === 'ArrowLeft') $('prevPhotoBtn').click();
        else if (e.key === 'ArrowRight') $('nextPhotoBtn').click();
        else if (e.key === 'f' || e.key === 'F') $('viewerFavBtn').click();
        return;
      }

      if (!$('cameraModal').classList.contains('hidden')) {
        if (e.key === ' ') {
          e.preventDefault();
          $('shutterBtn').click();
        }
        return;
      }

      if ((e.key === 'l' || e.key === 'L') && getPinMeta()) {
        showLockScreen();
      }
    });

    // Settings Modal
    $('settingsBtn').addEventListener('click', () => {
      refreshSettingsModal();
      $('settingsModal').classList.remove('hidden');
    });
    $('closeSettingsBtn').addEventListener('click', () => $('settingsModal').classList.add('hidden'));

    $('setPinBtn').addEventListener('click', async () => {
      const val = $('newPinInput').value.trim();
      if (!/^\d{4,6}$/.test(val)) {
        showToast('Enter a 4 to 6 digit PIN');
        return;
      }
      await enableOrUpdatePin(val);
      $('newPinInput').value = '';
      refreshSettingsModal();
      showToast('PIN lock enabled');
    });

    $('removePinBtn').addEventListener('click', async () => {
      await disablePin();
      refreshSettingsModal();
      showToast('PIN lock removed');
    });

    $('toggleBioBtn').addEventListener('click', async () => {
      const s = getSettings();
      if (!getPinMeta()) {
        showToast('Set a PIN first');
        return;
      }
      if (!s.biometricEnabled) {
        try {
          await registerBiometricCredential();
          s.biometricEnabled = true;
          saveSettings(s);
          refreshSettingsModal();
          showToast('Biometric unlock enabled');
        } catch (err) {
          showToast(err.message || 'Biometrics not supported here');
        }
      } else {
        s.biometricEnabled = false;
        saveSettings(s);
        safeLS.remove(LS_BIO_CRED);
        await idbDelete(STORE_KEYSTORE, 'master_wrapped_bio');
        refreshSettingsModal();
        showToast('Biometric unlock disabled');
      }
    });

    $('autoLockSelect').addEventListener('change', (e) => {
      const s = getSettings();
      s.autoLockSeconds = parseInt(e.target.value, 10);
      saveSettings(s);
      showToast('Auto-lock updated');
    });

    $('exportBackupBtn').addEventListener('click', async () => {
      if (!photos.length) {
        showToast('No items to export');
        return;
      }
      if (!hasWebCrypto) {
        showToast('Encrypted backups require HTTPS or localhost');
        return;
      }
      const pwd = await openDialog({
        title: 'Encrypt Backup (.cloak)',
        message: 'Choose a password (min 4 chars) to encrypt your photos & videos:',
        mode: 'prompt',
        inputType: 'password'
      });
      if (!pwd || pwd.length < 4) {
        if (pwd !== null) showToast('Password must be at least 4 characters');
        return;
      }
      await exportEncryptedBackup(pwd);
    });

    $('importBackupBtn').addEventListener('click', () => $('backupFileInput').click());
    $('backupFileInput').addEventListener('change', async (e) => {
      const file = e.target.files[0];
      e.target.value = '';
      if (!file) return;
      const pwd = await openDialog({
        title: 'Decrypt Backup (.cloak)',
        message: 'Enter the password used to create this backup:',
        mode: 'prompt',
        inputType: 'password'
      });
      if (!pwd) return;
      try {
        await restoreEncryptedBackup(file, pwd);
      } catch (_) {
        showToast('Wrong password or invalid backup');
      }
    });

    $('wipeAllBtn').addEventListener('click', async () => {
      const ok = await openDialog({
        title: 'Wipe Entire Vault?',
        message: 'This permanently deletes all encrypted photos, videos, and albums. Cannot be undone.'
      });
      if (!ok) return;
      clearDecryptedMemoryCache();
      await idbClear(STORE_PHOTOS);
      await idbClear(STORE_ALBUMS);
      photos = [];
      albums = [];
      activeAlbumId = null;
      $('settingsModal').classList.add('hidden');
      renderAlbumControls();
      await renderGallery();
      showToast('All vault data wiped');
    });

    // Auto-lock on background / tab switch
    document.addEventListener('visibilitychange', () => {
      const settings = getSettings();
      if (!getPinMeta()) return;
      if (document.hidden) {
        backgroundedAt = Date.now();
        if (settings.autoLockSeconds === 0) {
          showLockScreen('Locked automatically');
        }
      } else if (backgroundedAt !== null) {
        const elapsed = (Date.now() - backgroundedAt) / 1000;
        backgroundedAt = null;
        if (settings.autoLockSeconds > 0 && elapsed >= settings.autoLockSeconds) {
          showLockScreen('Locked after inactivity');
        }
      }
    });

    // PWA Install prompt (Desktop Chrome/Edge & Android Chrome)
    window.addEventListener('beforeinstallprompt', (e) => {
      e.preventDefault();
      deferredInstallPrompt = e;
      $('installPwaBtn').classList.remove('hidden');
    });
    $('installPwaBtn').addEventListener('click', async () => {
      if (!deferredInstallPrompt) return;
      deferredInstallPrompt.prompt();
      await deferredInstallPrompt.userChoice;
      deferredInstallPrompt = null;
      $('installPwaBtn').classList.add('hidden');
    });
  }

  // --- Boot ---
  async function init() {
    if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
      navigator.serviceWorker.register('./sw.js').catch(() => {});
    }
    await openDB();
    wireEvents();
    updateHeaderSecurityState();

    const pinMeta = getPinMeta();
    if (pinMeta) {
      showLockScreen();
      return;
    }

    const onboarded = safeLS.get(LS_ONBOARDED);
    const existingPhotos = await idbGetAll(STORE_PHOTOS);
    if (!onboarded && existingPhotos.length === 0) {
      $('setupScreen').classList.remove('hidden');
      setTimeout(() => $('setupPinInput').focus(), 60);
      return;
    }

    masterKey = await ensureUnlockedMasterKeyWithoutPin();
    await completeUnlock();
  }

  init();
})();
