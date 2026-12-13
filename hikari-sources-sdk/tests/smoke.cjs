'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = process.argv[2] || path.join(__dirname, '../examples/demo');
const bootstrap = path.join(__dirname, '../../app/src/main/resources/app/hikari/sources/bootstrap.js');

async function verifySettings(bootstrapCode) {
  const replies = new Map();
  const ctx = vm.createContext({
    __hk_done(id, success, payload) { replies.get(id)(success, payload); },
    __hk_fetch() { assert.fail('settings must not need a network call'); },
  });
  vm.runInContext(bootstrapCode, ctx, { timeout: 1000 });
  vm.runInContext(`
    function read(input, settings) {
      return { input, settings, frozen: Object.isFrozen(settings), ownOnly: Object.getPrototypeOf(settings) === null };
    }
    Hikari.register({ search: read, details: read, episodes: read, streams: read, popular: read, latest: read });
  `, ctx, { timeout: 1000 });
  let seq = 0;
  function invoke(name, input, settings) {
    const args = [JSON.stringify(input)];
    if (settings !== undefined) args.push(JSON.stringify(settings));
    return new Promise((resolve, reject) => {
      const id = String(++seq);
      const timer = setTimeout(() => reject(new Error(name + ' did not reply')), 2000);
      replies.set(id, (success, payload) => {
        clearTimeout(timer);
        replies.delete(id);
        if (success === '1') resolve(JSON.parse(payload));
        else reject(new Error(payload));
      });
      ctx.__hk_invoke(id, name, JSON.stringify(args));
    });
  }
  const input = { id: 'opaque' };
  const settings = { completedOnly: true, mirror: 'main', prefix: 'Ж' };
  for (const name of ['search', 'details', 'episodes', 'streams', 'popular', 'latest']) {
    assert.deepEqual(await invoke(name, input, settings), { input, settings, frozen: true, ownOnly: true });
  }
  assert.deepEqual(await invoke('details', input), { input, settings: {}, frozen: true, ownOnly: true });
  const other = { ...settings, mirror: 'backup' };
  const [first, second] = await Promise.all([invoke('search', input, settings), invoke('search', input, other)]);
  assert.deepEqual(first.settings, settings);
  assert.deepEqual(second.settings, other);
}

async function main() {
  const manifest = JSON.parse(fs.readFileSync(path.join(source, 'manifest.json'), 'utf8'));
  const pending = new Map();
  let sequence = 0;
  const context = vm.createContext({
    __hk_done(id, success, payload) {
      const finish = pending.get(id);
      assert.ok(finish, 'unexpected callback');
      pending.delete(id);
      finish(success, payload);
    },
    __hk_fetch() {
      assert.fail('the demo catalogue must not need a network call');
    },
  });
  for (const file of [bootstrap, path.join(source, 'index.js')]) {
    vm.runInContext(fs.readFileSync(file, 'utf8'), context, { filename: file, timeout: 1000 });
  }

  function invoke(name, args, settings) {
    return new Promise((resolve, reject) => {
      const id = String(++sequence);
      const timeout = setTimeout(() => reject(new Error(`${name} callback timed out`)), 2000);
      pending.set(id, (success, payload) => {
        clearTimeout(timeout);
        if (success === '1') resolve(JSON.parse(payload));
        else reject(new Error(payload));
      });
      const wire = [JSON.stringify(args)];
      if (settings !== undefined) wire.push(JSON.stringify(settings));
      context.__hk_invoke(id, name, JSON.stringify(wire));
    });
  }

  assert.equal(manifest.apiVersion, 1);
  assert.equal(manifest.popular, true);
  assert.deepEqual(await invoke('validate', {}), { popular: true, latest: false });
  const popular = await invoke('popular', { page: 1 });
  assert.equal(popular.items.length, 1);
  assert.equal(popular.hasNext, false);
  const search = await invoke('search', { page: 1, query: 'ЦВЕТОК' });
  assert.deepEqual(search, popular);
  assert.deepEqual(await invoke('search', { page: 1, query: 'flower' }), popular);
  for (const response of [
    await invoke('popular', { page: 2 }),
    await invoke('search', { page: 1, query: 'no such title' }),
    await invoke('search', { page: 1, query: ' ' }),
    await invoke('search', { page: 2, query: 'flower' }),
  ]) assert.deepEqual(response, { items: [], hasNext: false });

  for (const listing of [popular, search]) {
    const { id, title } = listing.items[0];
    assert.equal(typeof id, 'string');
    assert.ok(id && title);
    const details = await invoke('details', { id });
    assert.equal(details.title, title);
    assert.ok(details.description);
    const episodes = await invoke('episodes', { id });
    assert.equal(episodes.length, 1);
    assert.equal(episodes[0].number, 1);
    assert.ok(episodes[0].id);
    const streams = await invoke('streams', { id: episodes[0].id });
    assert.equal(streams.length, 1);
    const video = new URL(streams[0].url);
    assert.equal(video.protocol, 'https:');
    assert.equal(video.port, '');
    assert.equal(video.username, '');
    assert.equal(video.password, '');
    assert.deepEqual(manifest.domains, [video.hostname]);
    assert.match(video.pathname, /\/flower\.mp4$/);
  }
  await assert.rejects(invoke('details', { id: 'not-found' }), /не найден/i);
  assert.deepEqual(await invoke('episodes', { id: 'not-found' }), []);
  assert.deepEqual(await invoke('streams', { id: 'not-found' }), []);
  if (manifest.id === 'hikari.demo' && manifest.settings) {
    const defaults = Object.fromEntries(manifest.settings.map(field => [field.key, field.default]));
    assert.deepEqual(await invoke('popular', { page: 1 }, defaults), popular);
    const changed = { ...defaults, hideFromPopular: true, titleLanguage: 'en', titlePrefix: 'QA' };
    assert.deepEqual(await invoke('popular', { page: 1 }, changed), { items: [], hasNext: false });
    const item = (await invoke('search', { page: 1, query: 'ЦВЕТОК' }, changed)).items[0];
    assert.deepEqual(item, { id: popular.items[0].id, title: 'QA Flower' });
    assert.equal((await invoke('details', { id: item.id }, changed)).title, item.title);
  }
  await verifySettings(fs.readFileSync(bootstrap, 'utf8'));
  console.log('OK: demo catalogue, HTTPS MP4 and isolated per-call settings snapshots');
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
