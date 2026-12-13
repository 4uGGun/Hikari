// Public JavaScript API of Hikari Sources, version 1.
(function (g) {
  'use strict';
  const done = g.__hk_done;
  const request = g.__hk_fetch;
  const parse = JSON.parse;
  const stringify = JSON.stringify;
  const resolve = Promise.resolve.bind(Promise);
  const then = Function.prototype.call.bind(Promise.prototype.then);
  const apply = Reflect.apply;
  const create = Object.create;
  const freeze = Object.freeze;
  const define = Object.defineProperty;
  const own = Function.prototype.call.bind(Object.prototype.hasOwnProperty);
  const text = String;
  const pending = new Map();
  const get = pending.get.bind(pending);
  const set = pending.set.bind(pending);
  const remove = pending.delete.bind(pending);
  let seq = 0;
  let plugin;

  for (const key of ['__hk_done', '__hk_fetch', '__hk_log', '__hk_sniff', '__hk_timer', '__hk_b64']) {
    delete g[key];
  }

  const api = freeze({
    register(handlers) {
      if (plugin) throw new Error('A source is already registered');
      const methods = create(null);
      for (const key of ['search', 'details', 'episodes', 'streams', 'popular', 'latest', 'findTitle', 'resolveTorrent', 'selectTorrentFile']) {
        const required = key === 'search' || key === 'details' || key === 'episodes' || key === 'streams';
        if (!handlers || !own(handlers, key) || typeof handlers[key] !== 'function') {
          if (required) throw new Error('Missing handler: ' + key);
        } else {
          methods[key] = handlers[key];
        }
      }
      plugin = freeze(methods);
    },
    fetch(url, options) {
      const params = options || {};
      return new Promise((ok, fail) => {
        const id = text(++seq);
        const payload = stringify({
          url: text(url),
          method: params.method || 'GET',
          headers: params.headers || {},
          body: params.body,
          redirect: false
        });
        set(id, { ok, fail });
        try {
          request(id, payload);
        } catch (e) {
          remove(id);
          fail(e);
        }
      });
    }
  });

  define(g, 'Hikari', { value: api });
  define(g, '__hk_fetch_done', { value: function (id, success, payload) {
    const waiting = get(id);
    if (!waiting) return;
    remove(id);
    if (success !== '1') {
      waiting.fail(new Error(payload));
      return;
    }
    try {
      const r = parse(payload);
      const body = r.body;
      waiting.ok(freeze({
        status: r.status,
        ok: r.status >= 200 && r.status < 300,
        url: r.url,
        headers: freeze(r.headers),
        text: () => body,
        json: () => parse(body)
      }));
    } catch (e) {
      waiting.fail(e);
    }
  } });
  define(g, '__hk_invoke', { value: function (id, name, args) {
    const result = then(resolve(), () => {
      if (!plugin) throw new Error('Call Hikari.register()');
      if (name === 'validate') return { popular: !!plugin.popular, latest: !!plugin.latest };
      if (name === 'findTitle' && !own(plugin, name)) return null;
      if (!own(plugin, name)) throw new Error('Missing handler: ' + name);
      const wire = parse(args);
      const input = parse(wire[0]);
      const settings = create(null);
      if (own(wire, 1)) {
        const values = parse(wire[1]);
        for (const key in values) {
          if (own(values, key)) settings[key] = values[key];
        }
      }
      return apply(plugin[name], undefined, [input, freeze(settings)]);
    });
    then(then(result, value => {
      const encoded = stringify(value);
      if (encoded === undefined) throw new Error('Handler did not return JSON');
      if (encoded.length > 1024 * 1024) throw new Error('Handler result is too large');
      done(id, '1', encoded);
    }), undefined, error => {
      done(id, '0', text(error && error.message || error).slice(0, 300));
    });
  } });
})(globalThis);
