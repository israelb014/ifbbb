// ntfy client: poll cached messages, publish plain pushes and raw (E2./S2.) envelopes.
import { fetchRetry } from './util.mjs';

export const ntfyBase = () => (process.env.NTFY_BASE || 'https://ntfy.sh').replace(/\/+$/, '');

/** All cached "message" events since id (or "all"). Returns [{id,time,message,title,tags,attachment,click}]. */
export async function poll(topic, since) {
  const url = `${ntfyBase()}/${encodeURIComponent(topic)}/json?poll=1&since=${encodeURIComponent(since || 'all')}`;
  const res = await fetchRetry(url, {}, { timeoutMs: 20_000, retries: 2 });
  const text = await res.text();
  const out = [];
  for (const line of text.split('\n')) {
    if (!line.trim()) continue;
    try {
      const ev = JSON.parse(line);
      if (ev.event === 'message') out.push(ev);
    } catch { /* ignore */ }
  }
  out.sort((a, b) => (a.time - b.time));
  return out;
}

/** Publish a readable push. Uses query params (URL-encoded) so Hebrew titles survive. */
export async function publishPlain(topic, body, { title, tags, attach, click } = {}) {
  const q = new URLSearchParams();
  if (title) q.set('title', title);
  if (tags) q.set('tags', tags);
  if (attach) q.set('attach', attach);
  if (click) q.set('click', click);
  const qs = q.toString();
  const url = `${ntfyBase()}/${encodeURIComponent(topic)}${qs ? '?' + qs : ''}`;
  const res = await fetchRetry(url, {
    method: 'POST',
    headers: { 'content-type': 'text/plain; charset=utf-8' },
    body: Buffer.from(String(body || ' '), 'utf8'),
  }, { timeoutMs: 15_000, retries: 2 });
  return res.json().catch(() => ({}));
}

/** Publish a raw body (an "E2." / "S2." wire string). */
export async function publishRaw(topic, wire) {
  const url = `${ntfyBase()}/${encodeURIComponent(topic)}`;
  const res = await fetchRetry(url, {
    method: 'POST',
    headers: { 'content-type': 'text/plain' },
    body: wire,
  }, { timeoutMs: 15_000, retries: 2 });
  return res.json().catch(() => ({}));
}
