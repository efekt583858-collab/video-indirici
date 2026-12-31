(function () {
  'use strict';

  /* ---------- Yardımcılar ---------- */
  var util = (function () {
    var ENTITIES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

    function escapeHtml(value) {
      return String(value == null ? '' : value).replace(/[&<>"']/g, function (c) { return ENTITIES[c]; });
    }

    function formatSize(bytes) {
      var n = Number(bytes);
      if (!isFinite(n) || n < 0) return '—';
      var units = ['B', 'KB', 'MB', 'GB'];
      var i = 0;
      while (n >= 1024 && i < units.length - 1) { n /= 1024; i++; }
      return (i === 0 || n >= 100 ? Math.round(n) : n.toFixed(1).replace('.', ',')) + ' ' + units[i];
    }

    function $(id) { return document.getElementById(id); }

    return { escapeHtml: escapeHtml, formatSize: formatSize, $: $ };
  })();

  var $ = util.$;
  var escapeHtml = util.escapeHtml;

  /* ---------- API ---------- */
  // APK'da native köprü (window.Android), tarayıcıda HTTP API kullanılır.
  var NATIVE = !!(window.Android && typeof window.Android.health === 'function');

  var webApi = function () {
    var BASE = 'http://127.0.0.1:8765';

    // Bağlantı hatası: err.network = true. Sunucunun reddi: err.network = false.
    function request(path, body, timeout) {
      var controller = new AbortController();
      var timer = setTimeout(function () { controller.abort(); }, timeout);
      var options = { signal: controller.signal, cache: 'no-store' };
      if (body) {
        options.method = 'POST';
        options.headers = { 'Content-Type': 'application/json' };
        options.body = JSON.stringify(body);
      }
      return fetch(BASE + path, options).then(function (res) {
        return res.json().then(function (data) {
          if (!res.ok || !data || data.ok === false) {
            var err = new Error((data && data.error) || 'Sunucu hatası (' + res.status + ')');
            err.network = false;
            throw err;
          }
          return data;
        });
      }).catch(function (err) {
        if (err.network !== false) err.network = true;
        throw err;
      }).finally(function () {
        clearTimeout(timer);
      });
    }

    return {
      health: function () { return request('/api/health', null, 4000); },
      jobs: function () { return request('/api/jobs', null, 5000); },
      history: function () { return request('/api/history', null, 8000); },
      download: function (payload) { return request('/api/download', payload, 30000); },
      cancel: function (id) { return request('/api/cancel', { id: id }, 8000); }
    };
  };

  // Köprü hataları hiçbir zaman "ağ hatası" sayılmaz (err.network = false).
  var nativeApi = function () {
    function request(invoke, keepFailure) {
      return new Promise(function (resolve, reject) {
        var data = null;
        var message = '';
        try {
          data = JSON.parse(invoke());
        } catch (e) {
          message = 'Uygulama yanıtı okunamadı';
        }
        if (data && typeof data === 'object' && (keepFailure || data.ok !== false)) {
          resolve(data);
          return;
        }
        var err = new Error(message || (data && data.error) || 'Uygulama hatası');
        err.network = false;
        reject(err);
      });
    }

    return {
      // health ok:false dönse de error alanı ekranda gösterilebilsin diye çözülür.
      health: function () { return request(function () { return window.Android.health(); }, true); },
      jobs: function () { return request(function () { return window.Android.jobs(); }); },
      history: function () { return request(function () { return window.Android.history(); }); },
      download: function (payload) { return request(function () { return window.Android.download(JSON.stringify(payload)); }); },
      cancel: function (id) { return request(function () { return window.Android.cancel(id); }); },
      update: function () { return request(function () { return window.Android.update(); }); },
      cerezSil: function () { return request(function () { return window.Android.cerezSil(); }); }
    };
  };

  var api = NATIVE ? nativeApi() : webApi();

  /* ---------- Bildirim ---------- */
  var toast = (function () {
    var el = $('toast');
    var timer = null;
    return function (message, type) {
      el.textContent = message;
      el.dataset.type = type || 'info';
      el.classList.add('show');
      clearTimeout(timer);
      timer = setTimeout(function () { el.classList.remove('show'); }, type === 'error' ? 5000 : 2500);
    };
  })();

  /* ---------- Tamamlananlar ---------- */
  var historyView = (function () {
    var ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m5 12.5 4.5 4.5L19 7.5"/></svg>';
    var list = $('history');
    var empty = $('historyEmpty');
    var signature = '';
    var busy = false;
    var again = false;

    function render(files) {
      var next = JSON.stringify(files);
      if (next === signature) return;
      signature = next;
      list.innerHTML = files.map(function (f) {
        var uri = NATIVE && f.uri ? String(f.uri) : '';
        return '<li class="file"' + (uri ? ' data-uri="' + escapeHtml(uri) + '" role="button" tabindex="0"' : '') + '>' + ICON +
          '<span class="file-name">' + escapeHtml(f.name) + '</span>' +
          '<span class="file-size">' + escapeHtml(util.formatSize(f.size)) + '</span>' +
          (uri ? '<span class="file-open">Aç</span>' : '') + '</li>';
      }).join('');
      empty.hidden = files.length > 0;
      $('doneCount').textContent = files.length || '';
    }

    function refresh() {
      if (busy) { again = true; return; }
      busy = true;
      api.history()
        .then(function (data) { render(data.files || []); })
        .catch(function () { /* bağlantı durumunu iş yoklaması belirler */ })
        .then(function () {
          busy = false;
          if (again) { again = false; refresh(); }
        });
    }

    function open(event) {
      var row = event.target.closest('[data-uri]');
      if (!row) return;
      event.preventDefault();
      try {
        window.Android.openFile(row.getAttribute('data-uri'));
      } catch (e) {
        toast('Dosya açılamadı', 'error');
      }
    }

    list.addEventListener('click', open);
    list.addEventListener('keydown', function (event) {
      if (event.key === 'Enter' || event.key === ' ') open(event);
    });

    return { refresh: refresh };
  })();

  /* ---------- Bağlantı durumu ---------- */
  var connection = (function () {
    var state = null; // null: henüz bilinmiyor
    var healthBusy = false;

    function set(online) {
      if (state === online) return;
      state = online;
      $('conn').dataset.state = online ? 'on' : 'off';
      $('connText').textContent = online ? 'Bağlı' : 'Bağlı değil';
      $('offline').hidden = online;
      $('main').hidden = !online;
      form.setOnline(online);
      if (online) {
        check();
        historyView.refresh();
      } else if (document.activeElement) {
        document.activeElement.blur();
      }
    }

    function applyHealth(data) {
      if (data.downloadDir) $('folderPath').textContent = data.downloadDir;
      var missing = [];
      if (data.ytdlp === false) missing.push('yt-dlp');
      if (data.ffmpeg === false) missing.push('ffmpeg');
      $('toolNotice').textContent = missing.length
        ? (NATIVE ? 'Eksik araç: ' : 'Termux\'ta eksik araç: ') + missing.join(', ') + '. İndirmeler başarısız olabilir.'
        : '';
      $('toolNotice').hidden = !missing.length;
    }

    /* Native mod: sunucu kartı yok; hazır / hazırlanıyor / hata durumları. */
    var updating = false;
    var updateStarted = 0; // kullanıcı güncellemesi beklenirken başlangıç zamanı
    var sawUpdating = false;
    var version = '';

    function renderNative(ready, error) {
      var wasReady = state === true;
      state = ready;
      $('conn').dataset.state = ready ? 'on' : error ? 'off' : 'prep';
      $('connText').textContent = ready ? 'Hazır' : error ? 'Hata' : 'Hazırlanıyor…';
      $('prepNotice').hidden = ready || !!error;
      $('initError').hidden = ready || !error;
      var message = ready || !error ? '' : String(error);
      if ($('initErrorText').textContent !== message) $('initErrorText').textContent = message;
      if (!ready) $('toolNotice').hidden = true;
      $('engine').hidden = false;
      $('ytdlpVersion').textContent = version || 'bilinmiyor';
      $('updateBtn').disabled = !ready || updating;
      $('updateBtn').textContent = updating ? 'Güncelleniyor…' : 'Güncelle';
      form.setOnline(ready);
      if (ready && !wasReady) historyView.refresh();
    }

    function applyNative(data) {
      var ready = data.ok !== false && data.ready === true;
      if (data.downloadDir) $('folderPath').textContent = data.downloadDir;
      if (data.ytdlpVersion) version = data.ytdlpVersion;
      if (typeof data.cerez === 'boolean') renderCookie(data.cerez);
      if (ready) applyHealth(data);
      if (data.updating) {
        updating = true;
        sawUpdating = true;
      } else if (updating && (sawUpdating || Date.now() - updateStarted > 2000)) {
        // Köprü bayrağı geç kaldırabilir: hiç görülmediyse kısa süre beklenir.
        updating = false;
        sawUpdating = false;
        if (data.error) toast('Güncellenemedi: ' + data.error, 'error');
        else toast('yt-dlp güncel: ' + (version || 'bilinmiyor'), 'ok');
      }
      renderNative(ready, data.error || (data.ok === false ? 'Uygulama başlatılamadı' : ''));
    }

    /* Çerez dosyası (yalnız native). */
    function renderCookie(present) {
      $('cookieStatus').textContent = present ? 'Tanımlı' : 'Tanımlı değil';
      $('cookieDeleteBtn').hidden = !present;
    }

    function pickCookie() {
      try {
        window.Android.cerezSec(); // sonuç health yoklamasında görünür
      } catch (e) {
        toast('Dosya seçici açılamadı', 'error');
      }
    }

    function deleteCookie() {
      var button = $('cookieDeleteBtn');
      button.disabled = true;
      api.cerezSil().then(function () {
        toast('Çerez dosyası silindi', 'ok');
        return check();
      }, function (err) {
        toast('Silinemedi: ' + err.message, 'error');
      }).then(function () {
        button.disabled = false;
      });
    }

    function startUpdate() {
      if (updating) return;
      updating = true;
      sawUpdating = false;
      updateStarted = Date.now();
      renderNative(state === true, '');
      api.update().then(function () {
        check();
      }, function (err) {
        updating = false;
        renderNative(state === true, '');
        toast('Güncellenemedi: ' + err.message, 'error');
      });
    }

    function check() {
      if (NATIVE) {
        return api.health().then(function (data) {
          applyNative(data);
          return state === true;
        }).catch(function (err) {
          renderNative(false, err.message);
          return false;
        });
      }
      if (healthBusy) return Promise.resolve(state === true);
      healthBusy = true;
      return api.health().then(function (data) {
        healthBusy = false;
        applyHealth(data);
        set(true);
        return true;
      }, function () {
        healthBusy = false;
        set(false);
        return false;
      });
    }

    if (NATIVE) {
      $('folderPath').textContent = 'İndirilenler/VideoIndirici';
      $('conn').dataset.state = 'prep';
      $('connText').textContent = 'Hazırlanıyor…';
      $('prepNotice').hidden = false;
      $('updateBtn').addEventListener('click', startUpdate);
      $('initRetryBtn').addEventListener('click', function () {
        // Kısa süre "Hazırlanıyor" gösterilir, böylece dokunuş görünür olur.
        renderNative(false, '');
        setTimeout(check, 400);
      });
      $('cookie').hidden = false;
      $('cookiePickBtn').addEventListener('click', pickCookie);
      $('cookieDeleteBtn').addEventListener('click', deleteCookie);
      // Dosya seçiciden dönünce 5 sn'lik yoklama beklenmez.
      window.addEventListener('focus', check);
      document.addEventListener('visibilitychange', function () {
        if (!document.hidden) check();
      });
    }

    return {
      // Native modda köprü hataları sunucu kartını açmaz.
      set: function (online) { if (!NATIVE) set(online); },
      check: check,
      isOnline: function () { return state === true; },
      needsHealth: function () { return NATIVE && (state !== true || updating); }
    };
  })();

  /* ---------- Aktif işler ---------- */
  var jobsView = (function () {
    var ACTIVE = { queued: 'Sırada', downloading: 'İndiriliyor', processing: 'İşleniyor' };
    var ERROR_MS = 8000;
    var list = $('jobs');
    var items = new Map(); // id -> { el, id, seq, expiring, timer }
    var seq = 0;           // eski yoklama yanıtının yeni işi silmesini önler
    var busy = false;

    function create(job) {
      var el = document.createElement('li');
      el.className = 'job';
      el.innerHTML =
        '<div class="job-head"><div class="job-info">' +
          '<div class="job-title">' + escapeHtml(job.title || job.url) + '</div>' +
          '<div class="job-status"></div>' +
        '</div>' +
        '<button type="button" class="icon-btn" data-cancel="' + escapeHtml(job.id) + '" aria-label="İndirmeyi iptal et">' +
          '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 6l12 12M18 6 6 18"/></svg></button></div>' +
        '<div class="bar" role="progressbar" aria-valuemin="0" aria-valuemax="100"><div class="fill"></div></div>' +
        '<div class="job-meta"><span class="pct"></span><span class="rate"></span></div>';
      list.appendChild(el);
      var item = { el: el, id: job.id, seq: seq, expiring: false, timer: null };
      items.set(job.id, item);
      return item;
    }

    function text(el, selector, value) {
      var node = el.querySelector(selector);
      if (node.textContent !== value) node.textContent = value;
    }

    function update(item, job) {
      var el = item.el;
      var pct = Math.max(0, Math.min(100, Number(job.progress) || 0));
      var processing = job.status === 'processing';
      var rate = [];
      if (job.status === 'downloading') {
        if (job.speed) rate.push(job.speed);
        if (job.eta) rate.push('Kalan ' + job.eta);
      }
      el.dataset.status = job.status;
      text(el, '.job-title', String(job.title || job.url || ''));
      text(el, '.job-status', ACTIVE[job.status]);
      text(el, '.pct', processing ? 'Dönüştürülüyor…' : '%' + pct.toFixed(1).replace('.', ','));
      text(el, '.rate', rate.join(' · '));
      el.querySelector('.fill').style.width = pct + '%';
      var bar = el.querySelector('.bar');
      if (processing) bar.removeAttribute('aria-valuenow');
      else bar.setAttribute('aria-valuenow', Math.round(pct));
    }

    function remove(id) {
      var item = items.get(id);
      if (!item) return;
      clearTimeout(item.timer);
      item.el.remove();
      items.delete(id);
      syncSection();
    }

    function syncSection() {
      var active = 0;
      items.forEach(function (item) { if (!item.expiring) active++; });
      $('activeSection').hidden = items.size === 0;
      $('activeCount').textContent = active || '';
    }

    // 403: Termux'taki yt-dlp'ye devredilir veya site uygulama içinde doğrulanır (yalnız native).
    function isForbidden(job) {
      return /\b403\b|forbidden/i.test(String(job.error || ''));
    }

    function hasBridge(name) {
      return !!(window.Android && typeof window.Android[name] === 'function');
    }

    function actionButton(method, style, label, failure) {
      var button = document.createElement('button');
      button.type = 'button';
      button.className = 'btn ' + style + ' job-action';
      button.textContent = label;
      button.dataset.method = method;
      button.dataset.failure = failure;
      return button;
    }

    function addActions(item, job) {
      if (!isForbidden(job)) return false;
      var termux = NATIVE && hasBridge('termuxIndir');
      var verify = hasBridge('siteyiAc');
      if (!termux && !verify) return false;
      var box = document.createElement('div');
      box.className = 'job-actions';
      if (termux) {
        box.appendChild(actionButton('termuxIndir', 'primary', 'Termux ile indir (güncel Python)', 'Termux başlatılamadı'));
        var hint = document.createElement('p');
        hint.className = 'job-hint';
        hint.textContent = 'Termux açık olmalı';
        box.appendChild(hint);
      }
      if (verify) box.appendChild(actionButton('siteyiAc', termux ? 'outline' : 'primary', 'Siteyi doğrula ve tekrar dene', 'Site açılamadı'));
      item.el.appendChild(box);
      item.el.classList.add('needs-auth');
      // Kart kendiliğinden kaybolmaz; çarpı düğmesi kapatır.
      var close = item.el.querySelector('[data-cancel]');
      close.disabled = false;
      close.setAttribute('aria-label', 'Hatayı kapat');
      return true;
    }

    // Aynı iş yeniden başladıysa hata kartı normale döner.
    function revive(item) {
      clearTimeout(item.timer);
      item.expiring = false;
      var box = item.el.querySelector('.job-actions');
      if (box) box.remove();
      item.el.classList.remove('needs-auth');
      var cancel = item.el.querySelector('[data-cancel]');
      cancel.disabled = false;
      cancel.setAttribute('aria-label', 'İndirmeyi iptal et');
    }

    function setActionsDisabled(card, disabled) {
      card.querySelectorAll('.job-action').forEach(function (button) { button.disabled = disabled; });
    }

    function runAction(button) {
      var card = button.closest('.job');
      items.forEach(function (item) {
        if (item.el !== card) return;
        setActionsDisabled(card, true); // çift dokunuş ve iki yolun birden başlaması engellenir
        try {
          window.Android[button.dataset.method](item.id);
        } catch (e) {
          setActionsDisabled(card, false);
          toast(button.dataset.failure, 'error');
        }
      });
    }

    function enableActions() {
      if (document.hidden) return;
      setActionsDisabled(list, false);
    }

    // Yalnız izlenen (aktif görülen ya da bu ekrandan başlatılan) işlerin sonucu bildirilir.
    function finish(item, job) {
      if (item.expiring) {
        // Aktif hâli yoklamaya yakalanmadan yeni bir hata gelmiş olabilir.
        if (job.status === 'error' && job.error === item.error) return;
        revive(item);
      }
      if (job.status === 'error') {
        item.expiring = true;
        item.error = job.error;
        item.el.dataset.status = 'error';
        item.el.querySelector('.job-status').textContent = 'Hata: ' + (job.error || 'İndirme başarısız');
        toast(job.error || 'İndirme başarısız', 'error');
        if (!addActions(item, job)) item.timer = setTimeout(function () { remove(job.id); }, ERROR_MS);
      } else {
        remove(job.id);
        if (job.status === 'done') toast('İndirildi' + (job.filename ? ': ' + job.filename : ''), 'ok');
        else toast('İndirme iptal edildi');
      }
      historyView.refresh();
    }

    function apply(job) {
      var item = items.get(job.id);
      if (ACTIVE[job.status]) {
        if (item && item.expiring) revive(item);
        update(item || create(job), job);
      } else if (item) {
        finish(item, job);
      }
    }

    function render(jobs, requestSeq) {
      var seen = new Set();
      jobs.forEach(function (job) {
        seen.add(job.id);
        apply(job);
      });
      items.forEach(function (item, id) {
        if (!seen.has(id) && !item.expiring && item.seq < requestSeq) remove(id);
      });
      syncSection();
    }

    function add(job) {
      if (!items.has(job.id)) create(job);
      var item = items.get(job.id);
      item.seq = seq;
      if (ACTIVE[job.status] && item.expiring) revive(item);
      if (ACTIVE[job.status]) update(item, job);
      else finish(item, job);
      syncSection();
    }

    function poll() {
      if (busy) return;
      busy = true;
      var requestSeq = ++seq;
      api.jobs().then(function (data) {
        connection.set(true);
        render(data.jobs || [], requestSeq);
      }).catch(function () {
        connection.set(false);
      }).then(function () {
        busy = false;
      });
    }

    window.addEventListener('focus', enableActions);
    document.addEventListener('visibilitychange', enableActions);

    list.addEventListener('click', function (event) {
      var action = event.target.closest('.job-action');
      if (action) {
        if (!action.disabled) runAction(action);
        return;
      }
      var button = event.target.closest('[data-cancel]');
      if (!button || button.disabled) return;
      var card = button.closest('.job');
      if (card.classList.contains('needs-auth')) {
        items.forEach(function (item) { if (item.el === card) remove(item.id); });
        return;
      }
      button.disabled = true;
      api.cancel(button.getAttribute('data-cancel')).catch(function (err) {
        button.disabled = false;
        toast(err.network ? 'İptal edilemedi: sunucuya ulaşılamadı' : err.message, 'error');
      });
    });

    return { poll: poll, add: add };
  })();

  /* ---------- İndirme formu ---------- */
  var form = (function () {
    var formEl = $('form');
    var input = $('url');
    var button = $('downloadBtn');
    var clearButton = $('clearBtn');
    var sending = false;
    var online = false;

    function value(name) { return formEl.querySelector('input[name="' + name + '"]:checked').value; }

    function sync() {
      button.disabled = sending || !online;
      $('downloadText').textContent = sending ? 'Gönderiliyor…' : 'İndir';
      clearButton.hidden = !input.value;
    }

    function syncMode() {
      var audio = value('mode') === 'audio';
      $('quality').hidden = audio;
      $('subsWrap').hidden = audio;
    }

    function submit(event) {
      event.preventDefault();
      if (sending || !online) return;
      var url = input.value.trim();
      if (!url) {
        toast('Önce bir bağlantı yapıştır', 'error');
        input.focus();
        return;
      }
      var audio = value('mode') === 'audio';
      sending = true;
      sync();
      input.blur();
      api.download({
        url: url,
        mode: value('mode'),
        quality: value('quality'),
        subtitles: !audio && $('subtitles').checked,
        playlist: $('playlist').checked
      }).then(function (data) {
        // İstek sürerken yazılan yeni bağlantı silinmesin.
        if (input.value.trim() === url) input.value = '';
        toast('İndirme sıraya alındı', 'ok');
        if (data.job) jobsView.add(data.job);
      }).catch(function (err) {
        toast(err.network ? 'Sunucuya ulaşılamadı' : err.message, 'error');
        if (err.network) connection.check();
      }).then(function () {
        sending = false;
        sync();
      });
    }

    function paste() {
      try {
        navigator.clipboard.readText().then(function (clip) {
          if (!clip || !clip.trim()) return;
          input.value = clip.trim();
          sync();
        }).catch(function () { /* izin yok: sessiz geç */ });
      } catch (e) { /* pano API'si yok: sessiz geç */ }
    }

    formEl.addEventListener('submit', submit);
    formEl.addEventListener('change', syncMode);
    input.addEventListener('input', sync);
    $('pasteBtn').addEventListener('click', paste);
    clearButton.addEventListener('click', function () {
      input.value = '';
      sync();
      input.focus();
    });
    syncMode();
    sync();

    return {
      setOnline: function (next) { online = next; sync(); }
    };
  })();

  /* ---------- Sunucu kapalı ekranı ---------- */
  (function () {
    var copyTimer = null;

    function legacyCopy(value) {
      var area = document.createElement('textarea');
      area.value = value;
      area.setAttribute('readonly', '');
      area.style.position = 'fixed';
      area.style.opacity = '0';
      document.body.appendChild(area);
      area.select();
      var ok = false;
      try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
      area.remove();
      return ok;
    }

    function feedback(ok) {
      $('copyText').textContent = ok ? 'Kopyalandı' : 'Kopyalanamadı, komutu basılı tut';
      clearTimeout(copyTimer);
      copyTimer = setTimeout(function () { $('copyText').textContent = 'Komutu kopyala'; }, 2000);
    }

    $('copyBtn').addEventListener('click', function () {
      var command = $('command').textContent;
      var fallback = function () { feedback(legacyCopy(command)); };
      try {
        navigator.clipboard.writeText(command).then(function () { feedback(true); }, fallback);
      } catch (e) {
        fallback();
      }
    });

    $('retryBtn').addEventListener('click', function () {
      var button = this;
      button.disabled = true;
      button.textContent = 'Deneniyor…';
      connection.check().then(function (ok) {
        button.disabled = false;
        button.textContent = 'Tekrar Dene';
        if (!ok) toast('Sunucuya hâlâ ulaşılamıyor', 'error');
      });
    });
  })();

  /* ---------- Başlat ---------- */
  connection.check().then(function () {
    function pollJobs() {
      if (!NATIVE || connection.isOnline()) jobsView.poll();
    }
    pollJobs();
    setInterval(pollJobs, 700);
    setInterval(function () {
      if (connection.needsHealth()) connection.check();
    }, 700);
    setInterval(function () {
      if (connection.isOnline()) historyView.refresh();
      if (NATIVE) connection.check(); // arka planda başlayan güncellemeyi de yakalar
    }, 5000);
  });
})();
