// RSS / Atom parsing with cheerio (xml mode).
import * as cheerio from 'cheerio';
import { trimText } from './util.mjs';

const lc = (s) => String(s || '').toLowerCase();

function kids(el, names) {
  const set = names.map(lc);
  return (el.children || []).filter((c) => c.type === 'tag' && set.includes(lc(c.name)));
}

export function htmlToText(html) {
  if (!html) return '';
  const s = String(html);
  if (!/[<&]/.test(s)) return s.replace(/\s+/g, ' ').trim();
  const $ = cheerio.load(s);
  $('script,style').remove();
  $('br,p,div,li').each((_, e) => { $(e).append(' '); });
  return $.root().text().replace(/\s+/g, ' ').trim();
}

function firstImg(html) {
  if (!html || !/<img/i.test(html)) return '';
  const $ = cheerio.load(String(html));
  return $('img').first().attr('src') || '';
}

/** Parse RSS 2.0 / RSS 1.0 / Atom. Returns {title, items:[{id,title,link,summary,image,dateMs}]} in document order. */
export function parseFeed(xml) {
  const $ = cheerio.load(xml, { xml: true });
  const t = (el) => $(el).text().trim();
  const root = $.root();
  let channel = root.find('channel').first();
  const isAtom = root.find('feed').length > 0 && channel.length === 0;
  const feedTitle = isAtom ? t(kids(root.find('feed')[0], ['title'])[0]) : t(channel.length ? kids(channel[0], ['title'])[0] : null);
  const itemEls = isAtom ? root.find('entry').toArray() : root.find('item').toArray();
  const items = itemEls.map((el) => {
    const one = (names) => kids(el, names)[0];
    const title = htmlToText(t(one(['title'])));
    let link = '';
    if (isAtom) {
      const links = kids(el, ['link']);
      const alt = links.find((l) => !$(l).attr('rel') || $(l).attr('rel') === 'alternate') || links[0];
      link = alt ? $(alt).attr('href') || '' : '';
    } else {
      const l = one(['link']);
      link = l ? (t(l) || $(l).attr('href') || '') : '';
    }
    const guid = t(one(['guid', 'id', 'yt:videoId']));
    const rawSummary = t(one(['description', 'summary', 'content:encoded', 'content'])) ||
      $(el).find('media\\:description').first().text();
    const contentHtml = t(one(['content:encoded', 'content', 'description', 'summary']));
    let image = '';
    const thumb = $(el).find('media\\:thumbnail').first();
    if (thumb.length) image = thumb.attr('url') || '';
    if (!image) {
      const mc = $(el).find('media\\:content').filter((_, m) => {
        const a = $(m);
        return lc(a.attr('medium')) === 'image' || /^image\//.test(lc(a.attr('type'))) || /\.(jpe?g|png|webp|gif)(\?|$)/i.test(a.attr('url') || '');
      }).first();
      if (mc.length) image = mc.attr('url') || '';
    }
    if (!image) {
      const enc = kids(el, ['enclosure']).find((e) => /^image\//.test(lc($(e).attr('type'))));
      if (enc) image = $(enc).attr('url') || '';
    }
    if (!image) {
      const it = kids(el, ['itunes:image'])[0];
      if (it) image = $(it).attr('href') || '';
    }
    if (!image) image = firstImg(contentHtml) || firstImg(rawSummary);
    const dateStr = t(one(['pubDate', 'published', 'updated', 'dc:date']));
    const dateMs = dateStr ? Date.parse(dateStr) : NaN;
    return {
      id: guid || link || title,
      title,
      link: link.trim(),
      summary: trimText(htmlToText(rawSummary), 300),
      image: image.trim(),
      dateMs: Number.isFinite(dateMs) ? dateMs : null,
    };
  }).filter((i) => i.id);
  return { title: htmlToText(feedTitle), items };
}
