'use strict';

const title = { id: 'flower', title: 'Цветок (Flower)' };
const episode = { id: 'flower-1', number: 1, title: 'Демонстрационная серия' };
const media = 'https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4';

/** @param {Hikari.ListItem[]} items @returns {Hikari.Page} */
function pageOf(items) {
  return { items, hasNext: false };
}

/** @param {Hikari.Settings} [settings] @returns {Hikari.ListItem} */
function displayTitle(settings) {
  const language = settings?.titleLanguage;
  const name = language === 'ru' ? 'Цветок' : language === 'en' ? 'Flower' : title.title;
  const prefix = typeof settings?.titlePrefix === 'string' ? settings.titlePrefix.trim() : '';
  return { id: title.id, title: prefix ? prefix + ' ' + name : name };
}

Hikari.register({
  popular({ page }, settings) {
    return pageOf(page === 1 && settings?.hideFromPopular !== true ? [displayTitle(settings)] : []);
  },

  search({ page, query }, settings) {
    const term = query.trim().toLowerCase();
    const shown = displayTitle(settings);
    const matches = title.title.toLowerCase().includes(term) || shown.title.toLowerCase().includes(term);
    return pageOf(page === 1 && term && matches ? [shown] : []);
  },

  details({ id }, settings) {
    if (id !== title.id) throw new Error('Тайтл не найден');
    return {
      title: displayTitle(settings).title,
      description: 'Короткий видеопример Flower из MDN Web Docs.',
      genres: ['Демо'],
    };
  },

  episodes({ id }) {
    return id === title.id ? [episode] : [];
  },

  streams({ id }) {
    return id === episode.id ? [{ url: media }] : [];
  },
});