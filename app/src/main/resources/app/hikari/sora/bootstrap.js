// Hikari runtime for Sora modules (QuickJS).
// Mirrors the environment that the Sora/Sulfur app provides: console, fetch, fetchv2, networkFetch,
// atob/btoa, timers and the scraping helpers. Only strings cross the native bridge.
(function (g) {
  'use strict';

  var native = {
    log: g.__hk_log,
    done: g.__hk_done,
    fetch: g.__hk_fetch,
    sniff: g.__hk_sniff,
    timer: g.__hk_timer,
    b64: g.__hk_b64,
  };

  function str(v) {
    if (v === undefined) return 'undefined';
    if (v === null) return 'null';
    if (typeof v === 'string') return v;
    if (typeof v === 'function') return '[function]';
    try {
      var j = JSON.stringify(v);
      return j === undefined ? String(v) : j;
    } catch (e) {
      return String(v);
    }
  }

  function describe(e) {
    if (e instanceof Error) {
      var head = (e.name && e.name !== 'Error' ? e.name + ': ' : '') + (e.message || '');
      return e.stack ? head + '\n' + e.stack : head;
    }
    if (e && typeof e === 'object' && typeof e.message === 'string') return e.message;
    return str(e);
  }

  function logger(level) {
    return function () {
      var parts = [];
      for (var i = 0; i < arguments.length; i++) {
        var a = arguments[i];
        parts.push(a instanceof Error ? describe(a) : str(a));
      }
      native.log(level, parts.join(' '));
    };
  }

  var con = {
    log: logger('log'),
    info: logger('info'),
    debug: logger('debug'),
    trace: logger('debug'),
    warn: logger('warn'),
    error: logger('error'),
  };
  g.console = con;
  g.log = con.log;

  // ---- timers -------------------------------------------------------------------------------------
  var timers = {};
  var timerSeq = 0;

  function schedule(fn, ms, args, repeat) {
    var id = ++timerSeq;
    var delay = Math.max(repeat ? 10 : 0, Number(ms) || 0);
    timers[id] = { fn: fn, args: args, ms: delay, repeat: repeat };
    native.timer(String(id), String(delay));
    return id;
  }

  g.setTimeout = function (fn, ms) {
    return schedule(fn, ms, Array.prototype.slice.call(arguments, 2), false);
  };
  g.setInterval = function (fn, ms) {
    return schedule(fn, ms, Array.prototype.slice.call(arguments, 2), true);
  };
  g.clearTimeout = g.clearInterval = function (id) {
    delete timers[id];
  };
  g.queueMicrotask = function (fn) {
    Promise.resolve().then(fn);
  };
  g.__hk_timer_fire = function (id) {
    var t = timers[id];
    if (!t) return;
    if (t.repeat) native.timer(String(id), String(t.ms));
    else delete timers[id];
    try {
      if (typeof t.fn === 'function') t.fn.apply(g, t.args);
      else (0, eval)(String(t.fn));
    } catch (e) {
      con.error('timer: ' + describe(e));
    }
  };

  // ---- network ------------------------------------------------------------------------------------
  var requests = {};
  var requestSeq = 0;

  function nativeCall(kind, url, payload) {
    return new Promise(function (resolve, reject) {
      var id = String(++requestSeq);
      requests[id] = { resolve: resolve, reject: reject };
      if (kind === 'sniff') native.sniff(id, url, payload);
      else native.fetch(id, payload);
    });
  }

  g.__hk_fetch_done = function (id, ok, payload) {
    var r = requests[id];
    if (!r) return;
    delete requests[id];
    if (ok === '1') {
      var value;
      try {
        value = JSON.parse(payload);
      } catch (e) {
        r.reject(new Error('Bad native response: ' + e.message));
        return;
      }
      r.resolve(value);
    } else {
      r.reject(new Error(payload || 'Network error'));
    }
  };

  function headerObject(h) {
    var out = {};
    if (!h || typeof h !== 'object') return out;
    if (Array.isArray(h)) {
      h.forEach(function (p) {
        if (Array.isArray(p) && p.length >= 2) out[String(p[0])] = String(p[1]);
      });
      return out;
    }
    if (typeof h.forEach === 'function' && typeof h.get === 'function') {
      h.forEach(function (v, k) {
        out[String(k)] = String(v);
      });
      return out;
    }
    Object.keys(h).forEach(function (k) {
      var v = h[k];
      if (v !== undefined && v !== null && typeof v !== 'function') out[k] = String(v);
    });
    return out;
  }

  function bodyString(b) {
    if (b === undefined || b === null) return null;
    if (typeof b === 'string') return b;
    if (typeof b === 'object') return JSON.stringify(b);
    return String(b);
  }

  // Responses of the classic fetch() are plain strings (as in Sora). Browser-style code still works:
  // `await (await fetch(url)).text()`, `.json()`, `.ok`, `.status`.
  var meta = new Map();

  function remember(body, r) {
    meta.set(body, r);
    if (meta.size > 24) meta.delete(meta.keys().next().value);
  }

  function define(name, descriptor) {
    if (Object.getOwnPropertyDescriptor(String.prototype, name)) return;
    descriptor.configurable = true;
    descriptor.enumerable = false;
    Object.defineProperty(String.prototype, name, descriptor);
  }

  define('text', { writable: true, value: function () { return Promise.resolve(String(this)); } });
  define('json', {
    writable: true,
    value: function () {
      var s = String(this);
      return new Promise(function (resolve) { resolve(JSON.parse(s)); });
    },
  });
  define('status', { get: function () { var m = meta.get(String(this)); return m ? m.status : 200; } });
  define('ok', { get: function () { var m = meta.get(String(this)); return m ? m.status >= 200 && m.status < 300 : true; } });
  define('headers', {
    get: function () {
      var m = meta.get(String(this));
      var h = (m && m.headers) || {};
      return {
        get: function (k) { var v = h[String(k).toLowerCase()]; return v === undefined ? null : v; },
        has: function (k) { return h[String(k).toLowerCase()] !== undefined; },
      };
    },
  });

  var optionKeys = ['method', 'headers', 'body', 'redirect', 'encoding', 'mode', 'credentials', 'cache',
    'referrer', 'referrerPolicy', 'signal', 'keepalive', 'integrity', 'priority'];

  function isOptions(o) {
    if (!o || typeof o !== 'object' || Array.isArray(o)) return false;
    var keys = Object.keys(o);
    if (!keys.length) return false;
    for (var i = 0; i < keys.length; i++) if (optionKeys.indexOf(keys[i]) < 0) return false;
    return o.headers === undefined || o.headers === null || typeof o.headers === 'object';
  }

  g.fetch = function (url, second) {
    var o = isOptions(second) ? second : { headers: second };
    var method = String(o.method || 'GET').toUpperCase();
    var noBody = method === 'GET' || method === 'HEAD';
    return nativeCall('fetch', null, JSON.stringify({
      url: String(url),
      method: method,
      headers: headerObject(o.headers),
      body: noBody ? null : bodyString(o.body),
      redirect: o.redirect !== 'manual' && o.redirect !== 'error' && o.redirect !== false,
      encoding: o.encoding || null,
    })).then(function (r) {
      var body = r.body == null ? '' : String(r.body);
      remember(body, r);
      return body;
    });
  };

  function response(r) {
    return {
      headers: r.headers,
      status: r.status,
      ok: r.status >= 200 && r.status < 300,
      url: r.url,
      _data: r.body,
      text: function () {
        return Promise.resolve(this._data);
      },
      json: function () {
        try {
          return Promise.resolve(JSON.parse(this._data));
        } catch (e) {
          return Promise.reject('JSON parse error: ' + e.message);
        }
      },
    };
  }

  g.fetchv2 = function (url, headers, method, body, redirect, encoding) {
    method = String(method || 'GET').toUpperCase();
    var processedBody = null;
    if (method !== 'GET') processedBody = bodyString(body);
    return nativeCall('fetch', null, JSON.stringify({
      url: String(url),
      method: method,
      headers: headerObject(headers),
      body: processedBody,
      redirect: redirect === undefined || redirect === null ? true : !!redirect,
      encoding: encoding || null,
    })).then(response);
  };

  g.networkFetch = function (url, options) {
    options = options || {};
    if (typeof options === 'number') {
      options = { timeoutSeconds: options, headers: arguments[2] || {}, cutoff: arguments[3] || null };
    }
    var finalOptions = {
      timeoutSeconds: options.timeoutSeconds || 10,
      headers: headerObject(options.headers),
      cutoff: options.cutoff || null,
      returnHTML: !!options.returnHTML,
      returnCookies: options.returnCookies !== undefined ? !!options.returnCookies : true,
      clickSelectors: [].concat(options.clickSelectors || []),
      waitForSelectors: [].concat(options.waitForSelectors || []),
      maxWaitTime: options.maxWaitTime || 5,
      htmlContent: options.htmlContent || null,
    };
    return nativeCall('sniff', String(url || ''), JSON.stringify(finalOptions)).then(function (result) {
      return {
        url: result.originalUrl,
        requests: result.requests || [],
        html: result.html || null,
        cookies: result.cookies || null,
        success: !!result.success,
        error: result.error || null,
        totalRequests: (result.requests || []).length,
        cutoffTriggered: !!result.cutoffTriggered,
        cutoffUrl: result.cutoffUrl || null,
        htmlCaptured: !!result.htmlCaptured,
        cookiesCaptured: !!result.cookiesCaptured,
        elementsClicked: result.elementsClicked || [],
        waitResults: result.waitResults || {},
      };
    });
  };
  g.networkFetchWithHTML = function (url, timeoutSeconds) {
    return g.networkFetch(url, { timeoutSeconds: timeoutSeconds || 10, returnHTML: true, returnCookies: true });
  };
  g.networkFetchWithCutoff = function (url, cutoff, timeoutSeconds) {
    return g.networkFetch(url, { timeoutSeconds: timeoutSeconds || 10, cutoff: cutoff, returnCookies: true });
  };
  g.networkFetchWithClicks = function (url, clickSelectors, options) {
    options = options || {};
    return g.networkFetch(url, {
      timeoutSeconds: options.timeoutSeconds || 10,
      headers: options.headers || {},
      cutoff: options.cutoff || null,
      returnHTML: options.returnHTML || false,
      returnCookies: options.returnCookies !== undefined ? options.returnCookies : true,
      clickSelectors: Array.isArray(clickSelectors) ? clickSelectors : [clickSelectors],
      waitForSelectors: options.waitForSelectors || [],
      maxWaitTime: options.maxWaitTime || 5,
    });
  };
  g.networkFetchWithWaitAndClick = function (url, waitForSelectors, clickSelectors, options) {
    options = options || {};
    return g.networkFetch(url, {
      timeoutSeconds: options.timeoutSeconds || 10,
      headers: options.headers || {},
      cutoff: options.cutoff || null,
      returnHTML: options.returnHTML || false,
      returnCookies: options.returnCookies !== undefined ? options.returnCookies : true,
      clickSelectors: Array.isArray(clickSelectors) ? clickSelectors : [clickSelectors],
      waitForSelectors: Array.isArray(waitForSelectors) ? waitForSelectors : [waitForSelectors],
      maxWaitTime: options.maxWaitTime || 5,
    });
  };
  g.networkFetchFromHTML = function (htmlContent, options) {
    options = options || {};
    return g.networkFetch('', {
      timeoutSeconds: options.timeoutSeconds || 10,
      headers: options.headers || {},
      cutoff: options.cutoff || null,
      returnHTML: options.returnHTML || false,
      returnCookies: options.returnCookies !== undefined ? options.returnCookies : true,
      clickSelectors: options.clickSelectors || [],
      waitForSelectors: options.waitForSelectors || [],
      maxWaitTime: options.maxWaitTime || 5,
      htmlContent: htmlContent,
    });
  };
  g.networkFetchSimple = function (url, options) {
    options = options || {};
    if (typeof options === 'number') options = { timeoutSeconds: options };
    return g.networkFetch(url, {
      timeoutSeconds: options.timeoutSeconds || 5,
      htmlContent: options.htmlContent || null,
      headers: options.headers || {},
    }).then(function (r) {
      return { url: r.url, requests: r.requests, success: r.success, error: r.error, totalRequests: r.totalRequests };
    });
  };
  g.networkFetchSimpleFromHTML = function (htmlContent, options) {
    options = options || {};
    return g.networkFetchSimple('', { timeoutSeconds: options.timeoutSeconds || 5, htmlContent: htmlContent, headers: options.headers || {} });
  };

  // ---- base64 -------------------------------------------------------------------------------------
  g.btoa = function (s) {
    return native.b64('e', String(s));
  };
  g.atob = function (s) {
    return native.b64('d', String(s));
  };

  // ---- module invocation --------------------------------------------------------------------------
  g.__hk_invoke = function (id, name, argsJson) {
    var fn = g[name];
    if (typeof fn !== 'function') {
      try {
        fn = (0, eval)(name);
      } catch (e) {
        fn = undefined;
      }
    }
    if (typeof fn !== 'function') {
      native.done(id, '0', 'В модуле нет функции ' + name + '()');
      return;
    }
    var args;
    try {
      args = JSON.parse(argsJson);
    } catch (e) {
      args = [];
    }
    Promise.resolve()
      .then(function () {
        return fn.apply(g, args);
      })
      .then(
        function (r) {
          var out = null;
          if (r !== undefined && r !== null) {
            try {
              out = JSON.stringify(r);
            } catch (e) {
              out = JSON.stringify(String(r));
            }
          }
          native.done(id, '1', out === undefined ? null : out);
        },
        function (e) {
          native.done(id, '0', describe(e));
        }
      );
  };
})(globalThis);

// ---- scraping helpers (same as in Sora) ---------------------------------------------------------
function getElementsByTag(html, tag) {
  const regex = new RegExp(`<${tag}[^>]*>([\\s\\S]*?)<\/${tag}>`, 'gi');
  let result = [];
  let match;
  while ((match = regex.exec(html)) !== null) {
    result.push(match[1]);
  }
  return result;
}
function getAttribute(html, tag, attr) {
  const regex = new RegExp(`<${tag}[^>]*${attr}=["']?([^"' >]+)["']?[^>]*>`, 'i');
  const match = regex.exec(html);
  return match ? match[1] : null;
}
function getInnerText(html) {
  return html.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
}
function extractBetween(str, start, end) {
  const s = str.indexOf(start);
  if (s === -1) return '';
  const e = str.indexOf(end, s + start.length);
  if (e === -1) return '';
  return str.substring(s + start.length, e);
}
function stripHtml(html) {
  return html.replace(/<[^>]+>/g, '');
}
function normalizeWhitespace(str) {
  return str.replace(/\s+/g, ' ').trim();
}
function urlEncode(str) {
  return encodeURIComponent(str);
}
function urlDecode(str) {
  try { return decodeURIComponent(str); } catch (e) { return str; }
}
function htmlEntityDecode(str) {
  return str.replace(/&([a-zA-Z]+);/g, function (_, entity) {
    const entities = { quot: '"', apos: "'", amp: '&', lt: '<', gt: '>' };
    return entities[entity] || _;
  });
}
function transformResponse(response, fn) {
  try { return fn(response); } catch (e) { return response; }
}
