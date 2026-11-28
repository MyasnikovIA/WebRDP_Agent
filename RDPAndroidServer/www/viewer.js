(function () {
  'use strict';

  // ICE-серверы. Для работы внутри локальной сети достаточно STUN.
  // Для работы через NAT добавьте TURN (например, { urls: 'turn:...', username: '...', credential: '...' }).
  const ICE_SERVERS = [
    { urls: 'stun:stun.l.google.com:19302' }
  ];

  // ============================================================
  // DOM-элементы
  // ============================================================
  const serverScreen   = document.getElementById('server-screen');
  const deviceScreen   = document.getElementById('device-screen');
  const wrap           = document.getElementById('wrap');
  const video          = document.getElementById('video');
  const dropZone       = document.getElementById('drop-zone');
  const statusEl       = document.getElementById('status');
  const logEl          = document.getElementById('log');

  const inpWsUrl       = document.getElementById('inp-ws-url');
  const btnConnectSrv  = document.getElementById('btn-connect-server');
  const serverError    = document.getElementById('server-error');

  const deviceListEl   = document.getElementById('device-list');
  const devicePassEl   = document.getElementById('inp-device-pass');
  const deviceStatus   = document.getElementById('device-status');
  const deviceError    = document.getElementById('device-error');
  const btnRefresh     = document.getElementById('btn-refresh');
  const btnServerLogout = document.getElementById('btn-server-logout');
  const btnDisconnect  = document.getElementById('btn-disconnect');

  // ============================================================
  // Состояние
  // ============================================================
  let ws = null;
  let browserName = '';
  let currentSession = null;
  let currentDevice = null;
  let pc = null;
  let dc = null;

  // Флаг для блокировки повторных нажатий при подключении
  let isConnecting = false;

  // Базовый URL для HTTP-запросов (загрузка/скачивание файлов)
  const baseUrl = window.location.origin;

  // Утилиты
  const log         = (s) => { if (logEl) logEl.textContent = s; };
  const setStatus   = (s) => { if (statusEl) statusEl.textContent = s; };
  const serverErr   = (s) => { if (serverError) serverError.textContent = s || ''; };
  const deviceErr   = (s) => { if (deviceError) deviceError.textContent = s || ''; };
  const deviceSts   = (s) => { if (deviceStatus) deviceStatus.textContent = s || ''; };

  function showScreen(el) {
    document.querySelectorAll('.screen').forEach(s => s.classList.remove('active'));
    if (el) el.classList.add('active');
  }

  // ============================================================
  // Подключение к сигнальному серверу
  // ============================================================
  function defaultWsUrl() {
    const host = window.location.hostname || 'localhost';
    return `ws://${host}:8081`;
  }
  inpWsUrl.value = localStorage.getItem('rdp_ws_url') || defaultWsUrl();

  btnConnectSrv.addEventListener('click', () => {
    const url = inpWsUrl.value.trim();
    if (!url) { serverErr('Укажите URL сигнального сервера'); return; }
    if (!/^wss?:\/\//.test(url)) { serverErr('URL должен начинаться с ws:// или wss://'); return; }
    localStorage.setItem('rdp_ws_url', url);
    serverErr('');
    connectServer(url);
  });

  function connectServer(url) {
    disconnectAll();
    try {
      ws = new WebSocket(url);
    } catch (e) {
      serverErr('Не удалось открыть сокет: ' + e.message);
      return;
    }

    ws.onopen = () => {
      serverErr('');
      browserName = 'browser-' + Math.random().toString(36).slice(2, 10);
      ws.send(JSON.stringify({ type: 'register_win', name: browserName }));
    };

    ws.onmessage = (ev) => {
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }
      handleServerMessage(msg);
    };

    ws.onclose = () => {
      if (deviceScreen.classList.contains('active') || wrap.classList.contains('active')) {
        deviceErr('Соединение с сервером потеряно');
        resetToDeviceList();
      }
    };

    ws.onerror = () => {
      serverErr('Ошибка WebSocket. Проверьте URL и доступность сервера.');
    };
  }

  function wsSend(obj) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return false;
    try { ws.send(JSON.stringify(obj)); return true; }
    catch { return false; }
  }

  // ============================================================
  // Обработка сообщений от сервера
  // ============================================================
  function handleServerMessage(msg) {
    switch (msg.type) {
      case 'register_ok':
        showScreen(deviceScreen);
        deviceErr('');
        deviceSts('Ожидание списка устройств…');
        wsSend({ type: 'list' });
        break;

      case 'devices':
        renderDevices(msg.devices || []);
        break;

      case 'device_list_changed':
        wsSend({ type: 'list' });
        break;

      case 'connect_pending':
        deviceSts('Ожидание подтверждения на устройстве…');
        break;

      case 'connect_ok':
        currentSession = msg.session;
        isConnecting = false;
        deviceSts('');
        deviceErr('');
        beginWebRTC();
        break;

      case 'connect_err':
        isConnecting = false;
        deviceErr(translateConnectError(msg.reason));
        deviceSts('');
        resetToDeviceList();
        break;

      case 'answer':
        if (pc && msg.session === currentSession && msg.sdp) {
          pc.setRemoteDescription({ type: 'answer', sdp: msg.sdp })
            .catch(e => setStatus('Ошибка WebRTC (answer): ' + e.message));
        }
        break;

      case 'ice':
        if (pc && msg.session === currentSession && msg.candidate) {
          pc.addIceCandidate({
            sdpMid: msg.sdpMid,
            sdpMLineIndex: msg.sdpMLineIndex,
            candidate: msg.candidate
          }).catch(() => {});
        }
        break;

      case 'disconnected':
        // Сервер сообщает, что сессия закрыта (например, Android отключился)
        endSession('Устройство отключено: ' + (msg.reason || ''));
        break;

      case 'error':
        deviceErr('Сервер: ' + (msg.reason || 'error'));
        isConnecting = false;
        break;
    }
  }

  function translateConnectError(reason) {
    const map = {
      empty_target:        'Не выбрано устройство',
      target_not_found:    'Устройство не найдено',
      wrong_password:      'Неверный пароль',
      already_pending:     'Подключение уже выполняется',
      connect_timeout:     'Устройство не ответило',
      android_unreachable: 'Android недоступен',
      rejected_by_user:    'Пользователь отклонил подключение',
      internal_error:      'Внутренняя ошибка сервера'
    };
    return map[reason] || ('Ошибка подключения: ' + reason);
  }

  // ============================================================
  // Список устройств
  // ============================================================
  function renderDevices(devices) {
    deviceListEl.innerHTML = '';

    if (!devices.length) {
      const hint = document.createElement('div');
      hint.className = 'empty-hint';
      hint.textContent = 'Пока нет подключённых Android-устройств';
      deviceListEl.appendChild(hint);
      deviceSts('');
      return;
    }
    deviceSts('Устройств онлайн: ' + devices.length);

    for (const d of devices) {
      const item = document.createElement('div');
      item.className = 'device-item' + (d.online ? '' : ' offline');

      // Если идет подключение, блокируем клики по другим устройствам
      if (isConnecting) {
        item.style.opacity = '0.5';
        item.style.pointerEvents = 'none';
      }

      const left = document.createElement('div');
      const name = document.createElement('div');
      name.className = 'name';
      name.textContent = d.name || '(без имени)';
      const info = document.createElement('div');
      info.className = 'info';
      info.textContent = d.info || '';
      left.appendChild(name);
      left.appendChild(info);

      const go = document.createElement('div');
      go.className = 'go';
      go.textContent = isConnecting ? 'Ожидание...' : (d.online ? 'Подключиться →' : 'offline');

      item.appendChild(left);
      item.appendChild(go);

      if (d.online && !isConnecting) {
        item.addEventListener('click', () => requestConnect(d.name));
      }
      deviceListEl.appendChild(item);
    }
  }

  btnRefresh.addEventListener('click', () => {
    if (isConnecting) return;
    deviceErr('');
    wsSend({ type: 'list' });
  });

  btnServerLogout.addEventListener('click', () => { disconnectAll(); showScreen(serverScreen); });

  function requestConnect(deviceName) {
    deviceErr('');
    const pass = devicePassEl.value;
    if (!pass) { deviceErr('Введите пароль устройства'); devicePassEl.focus(); return; }

    isConnecting = true;
    currentDevice = deviceName;
    deviceSts('Подключение к ' + deviceName + '…');

    // Перерисовываем список, чтобы заблокировать кнопки
    wsSend({ type: 'list' });

    if (!wsSend({ type: 'connect', target: deviceName, pass })) {
      deviceErr('Нет соединения с сервером');
      isConnecting = false;
    }
  }

  // ============================================================
  // WebRTC
  // ============================================================
  async function beginWebRTC() {
    try {
      showScreen(wrap);
      wrap.focus();
      setStatus('Подключение… Подтвердите захват экрана на Android (если требуется).');
      log('');

      pc = new RTCPeerConnection({ iceServers: ICE_SERVERS });

      pc.ontrack = (e) => {
        if (e.streams && e.streams[0]) {
          video.srcObject = e.streams[0];
          video.muted = false;
          video.play().catch(err => console.log('Autoplay block:', err));
          setStatus('Трансляция активна');
        }
      };

      pc.oniceconnectionstatechange = () => {
        setStatus('ICE: ' + pc.iceConnectionState);
        if (pc.iceConnectionState === 'failed' || pc.iceConnectionState === 'disconnected') {
          endSession('WebRTC-соединение потеряно');
        }
      };

      pc.onicecandidate = (e) => {
        if (!e.candidate) return;
        wsSend({
          type: 'ice',
          session: currentSession,
          sdpMid: e.candidate.sdpMid,
          sdpMLineIndex: e.candidate.sdpMLineIndex,
          candidate: e.candidate.candidate
        });
      };

      dc = pc.createDataChannel('control');
      dc.onopen  = () => log('DataChannel открыт');
      dc.onclose = () => log('DataChannel закрыт');
      dc.onmessage = handleDataChannelMessage;

      pc.addTransceiver('video', { direction: 'recvonly' });
      pc.addTransceiver('audio', { direction: 'recvonly' });

      const offer = await pc.createOffer();
      await pc.setLocalDescription(offer);

      wsSend({
        type: 'offer',
        session: currentSession,
        sdp: offer.sdp
      });
    } catch (e) {
      console.error(e);
      endSession('Ошибка WebRTC: ' + e.message);
    }
  }

  function handleDataChannelMessage(ev) {
    let msg;
    try { msg = JSON.parse(ev.data); } catch { return; }

    if (msg.t === 'download') {
      log('Устройство предлагает файл: ' + msg.filename);
      const a = document.createElement('a');
      a.href = baseUrl + msg.url;
      a.download = msg.filename;
      document.body.appendChild(a);
      a.click();
      setTimeout(() => { document.body.removeChild(a); }, 100);
    }
  }

  // ============================================================
  // Завершение сессии и очистка
  // ============================================================
  btnDisconnect.addEventListener('click', () => endSession('Отключено пользователем'));

  function endSession(reason) {
    if (currentSession) {
      wsSend({ type: 'disconnect', session: currentSession });
    }

    if (dc) { try { dc.close(); } catch {} dc = null; }
    if (pc) { try { pc.close(); } catch {} pc = null; }

    video.srcObject = null;
    currentSession = null;
    currentDevice = null;
    isConnecting = false;
    log('');

    if (ws && ws.readyState === WebSocket.OPEN) {
      resetToDeviceList();
      deviceSts(reason || 'Отключено');
    } else {
      showScreen(serverScreen);
    }
  }

  function resetToDeviceList() {
    showScreen(deviceScreen);
    isConnecting = false;
    if (ws && ws.readyState === WebSocket.OPEN) {
      wsSend({ type: 'list' });
    }
  }

  function disconnectAll() {
    if (currentSession) wsSend({ type: 'disconnect', session: currentSession });
    if (dc) { try { dc.close(); } catch {} dc = null; }
    if (pc) { try { pc.close(); } catch {} pc = null; }
    if (ws) { try { ws.close(); } catch {} ws = null; }
    video.srcObject = null;
    currentSession = null;
    currentDevice = null;
    isConnecting = false;
    deviceListEl.innerHTML = '';
    deviceSts('');
    deviceErr('');
  }

  // При закрытии вкладки сервер увидит onClose и принудительно закроет все сессии
  window.addEventListener('beforeunload', () => {
    if (ws) { try { ws.close(); } catch {} }
    if (pc) { try { pc.close(); } catch {} }
  });

  // ============================================================
  // Ввод: tap / longpress / swipe / scroll
  // ============================================================
  function getNormalizedCoords(e) {
    const rect = video.getBoundingClientRect();
    const vWidth = video.videoWidth;
    const vHeight = video.videoHeight;
    if (!vWidth || !vHeight) return null;

    const videoRatio = vWidth / vHeight;
    const elementRatio = rect.width / rect.height;
    let contentWidth, contentHeight, offsetX = 0, offsetY = 0;

    if (elementRatio > videoRatio) {
      contentHeight = rect.height;
      contentWidth = rect.height * videoRatio;
      offsetX = (rect.width - contentWidth) / 2;
    } else {
      contentWidth = rect.width;
      contentHeight = rect.width / videoRatio;
      offsetY = (rect.height - contentHeight) / 2;
    }

    const x = (e.clientX - rect.left - offsetX) / contentWidth;
    const y = (e.clientY - rect.top - offsetY) / contentHeight;

    if (x < 0 || x > 1 || y < 0 || y > 1) return null;
    return { x, y };
  }

  let pressTimer = null;
  let startCoords = null;
  let isSwiping = false;

  video.addEventListener('mousedown', (e) => {
    e.preventDefault();
    if (e.button === 2) { sendControl({ t: 'back' }); return; }
    if (e.button === 0) {
      const coords = getNormalizedCoords(e);
      if (coords) {
        startCoords = coords;
        isSwiping = false;
        pressTimer = setTimeout(() => {
          if (!isSwiping && startCoords) {
            sendControl({ t: 'longpress', x: startCoords.x, y: startCoords.y, ms: 800 });
            startCoords = null;
          }
        }, 600);
      }
    }
  });

  video.addEventListener('mousemove', (e) => {
    e.preventDefault();
    if (!startCoords) return;
    const coords = getNormalizedCoords(e);
    if (!coords) return;
    const dx = coords.x - startCoords.x;
    const dy = coords.y - startCoords.y;
    if (Math.sqrt(dx * dx + dy * dy) > 0.03) {
      isSwiping = true;
      if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
    }
  });

  video.addEventListener('mouseup', (e) => {
    e.preventDefault();
    if (pressTimer) { clearTimeout(pressTimer); pressTimer = null; }
    if (e.button === 0 && startCoords) {
      const endCoords = getNormalizedCoords(e);
      if (endCoords) {
        if (isSwiping) {
          sendControl({ t: 'swipe', x1: startCoords.x, y1: startCoords.y,
                        x2: endCoords.x, y2: endCoords.y, ms: 300 });
        } else {
          sendControl({ t: 'tap', x: endCoords.x, y: endCoords.y });
        }
      }
      startCoords = null;
    }
  });

  let lastScrollTime = 0;
  video.addEventListener('wheel', (e) => {
    e.preventDefault();
    const now = Date.now();
    if (now - lastScrollTime < 80) return;
    lastScrollTime = now;
    const coords = getNormalizedCoords(e);
    if (coords) sendControl({ t: 'scroll', x: coords.x, y: coords.y, deltaY: e.deltaY });
  }, { passive: false });

  video.addEventListener('contextmenu', (e) => e.preventDefault());

  // ============================================================
  // Клавиатура
  // ============================================================
  document.addEventListener('keydown', (e) => {
    if (['F5', 'F12', 'F11'].includes(e.key)) return;
    if (e.key === 'Backspace' || e.key === 'Enter' || e.key === 'Escape' || e.key === 'Tab') {
      e.preventDefault();
      sendControl({ t: 'key', key: e.key });
    }
  });

  document.addEventListener('keypress', (e) => {
    if (e.key.length === 1 && !e.ctrlKey && !e.altKey && !e.metaKey) {
      sendControl({ t: 'text', text: e.key });
    }
  });

  function sendControl(obj) {
    if (dc && dc.readyState === 'open') {
      try { dc.send(JSON.stringify(obj)); } catch {}
    }
  }

  // ============================================================
  // Drag & Drop: файлы на устройство через HTTP, уведомление через DataChannel
  // ============================================================
  window.addEventListener('dragenter', (e) => {
    e.preventDefault();
    if (wrap.classList.contains('active')) dropZone.style.display = 'flex';
  });
  window.addEventListener('dragover', (e) => e.preventDefault());
  window.addEventListener('dragleave', (e) => {
    e.preventDefault();
    if (e.relatedTarget === null || e.clientX === 0) dropZone.style.display = 'none';
  });

  window.addEventListener('drop', async (e) => {
    e.preventDefault();
    dropZone.style.display = 'none';
    const files = e.dataTransfer.files;
    if (!files.length) return;

    for (const file of files) {
      setStatus(`Загрузка: ${file.name}...`);
      try {
        // 1. Загружаем файл на сервер по HTTP
        const res = await fetch(`${baseUrl}/api/upload?name=${encodeURIComponent(file.name)}`, {
          method: 'POST',
          body: file
        });

        if (res.ok) {
          log(`Файл загружен на сервер: ${file.name}`);
          // 2. Отправляем команду Android-устройству скачать его
          sendControl({
            t: 'upload_ready',
            name: file.name,
            url: `/api/download?name=${encodeURIComponent(file.name)}`
          });
        } else {
          log(`Ошибка загрузки: ${res.status}`);
        }
      } catch (err) {
        log(`Сбой сети при загрузке ${file.name}`);
      }
    }
    setStatus('Трансляция активна');
  });
})();