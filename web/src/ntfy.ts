import { isSealed, isSecure } from './crypto2';
import type { Ctx, Pair } from './pair';
import { EMPTY_ENV, adoptRules, openEvent, openHistoryFile, openRulesFile, sealButton, sealRules } from './proto';
import type { ButtonRef, HistoryEntry, Rule, RulesEnvelope } from './types';

export const NTFY = 'https://ntfy.sh';
export const RAW = 'https://raw.githubusercontent.com/israelb014/ifbbb/main/cloud';

export interface NtfyMsg { id: string; time: number; event: string; topic: string; message?: string; title?: string; tags?: string[]; click?: string; attachment?: { url: string; name?: string } }

function parseNdjson(text: string): NtfyMsg[] {
  const out: NtfyMsg[] = [];
  for (const line of text.split('\n')) {
    const t = line.trim();
    if (!t) continue;
    try { const m = JSON.parse(t); if (m.event === 'message') out.push(m); } catch { /* skip */ }
  }
  return out;
}

const attCache = new Map<string, Promise<string | null>>();
/** ntfy turns bodies >4KB into an attachment ("You received a file: attachment.txt"); fetch it. */
export function isAttachmentBody(m: NtfyMsg): boolean {
  const a = m.attachment;
  if (isSecure(m.message) || !a?.url) return false;
  return a.url.startsWith(NTFY + '/file/') && (a.name === 'attachment.txt' || (m.message || '').startsWith('You received a file'));
}
/** Returns the E2 wire string of a message (inline or from its attachment), or null. */
export async function encBody(m: NtfyMsg): Promise<string | null> {
  if (isSealed(m.message)) return m.message!.trim();
  if (!isAttachmentBody(m)) return null;
  const url = m.attachment!.url;
  let p = attCache.get(url);
  if (!p) {
    p = fetch(url, { cache: 'no-store' })
      .then((r) => (r.ok ? r.text() : null))
      .then((t) => (t && isSealed(t) ? t.trim() : null))
      .catch(() => null);
    attCache.set(url, p);
  }
  return p;
}

export async function poll(topic: string, since: string): Promise<NtfyMsg[]> {
  const r = await fetch(`${NTFY}/${encodeURIComponent(topic)}/json?poll=1&since=${encodeURIComponent(since)}`, { cache: 'no-store' });
  if (!r.ok) throw new Error(`ntfy ${r.status}`);
  return parseNdjson(await r.text());
}

async function fetchRaw(file: string): Promise<string | null> {
  try {
    const r = await fetch(`${RAW}/${file}?t=${Date.now()}`, { cache: 'no-store' });
    if (!r.ok) return null;
    const t = (await r.text()).trim();
    return isSealed(t) ? t : null;
  } catch { return null; }
}

export interface RulesLoad { env: RulesEnvelope; source: 'repo' | 'ntfy' | 'none'; errors: string[] }

/** Newest of cloud/rules.enc (cloud-signed) and the newest valid "rules" envelope on the rules topic. */
export async function loadRules(ctx: Ctx): Promise<RulesLoad> {
  const errors: string[] = [];
  const [rawRes, ntfyRes] = await Promise.allSettled([fetchRaw('rules.enc'), poll(ctx.pair.r, 'all')]);
  let best: RulesEnvelope | null = null;
  let source: RulesLoad['source'] = 'none';
  if (rawRes.status === 'fulfilled' && rawRes.value) {
    const e = openRulesFile(ctx, rawRes.value);
    if (e) { best = e; source = 'repo'; }
  }
  if (ntfyRes.status === 'fulfilled') {
    for (const m of ntfyRes.value) {
      const body = await encBody(m);
      if (!body) continue;
      const e = adoptRules(ctx, [body], best);
      if (e && e !== best) { best = e; source = 'ntfy'; }
    }
  } else errors.push('ntfy');
  return { env: best || EMPTY_ENV, source, errors };
}

export async function publish(topic: string, body: string): Promise<string> {
  const r = await fetch(`${NTFY}/${encodeURIComponent(topic)}`, { method: 'POST', body });
  if (!r.ok) throw new Error(`ntfy ${r.status}`);
  const j = await r.json().catch(() => ({}));
  return j.id || '';
}

export async function publishRules(ctx: Ctx, rules: Rule[], buttons: ButtonRef[]): Promise<RulesEnvelope> {
  const { env, wire } = sealRules(ctx, rules, buttons);
  await publish(ctx.pair.r, wire);
  return env;
}

export async function publishButton(ctx: Ctx, ruleId: string): Promise<void> {
  await publish(ctx.pair.e, sealButton(ctx, ruleId));
}

export async function loadHistoryRepo(ctx: Ctx): Promise<HistoryEntry[]> {
  const t = await fetchRaw('history.enc');
  return t ? openHistoryFile(ctx, t) : [];
}

export async function loadHistoryRecent(ctx: Ctx): Promise<{ entries: HistoryEntry[]; lastId: string }> {
  const msgs = await poll(ctx.pair.e, '12h');
  const entries: HistoryEntry[] = [];
  for (const m of msgs) {
    const body = await encBody(m);
    if (!body) continue;
    const e = openEvent(ctx, body, m.time * 1000);
    if (e) entries.push(e);
  }
  return { entries, lastId: msgs.length ? msgs[msgs.length - 1].id : '' };
}

/** Dedupe by id, drop "fire" entries that already have a matching history entry, newest first. */
export function mergeHistory(...lists: HistoryEntry[][]): HistoryEntry[] {
  const byId = new Map<string, HistoryEntry>();
  for (const l of lists) for (const e of l) if (e && e.id && !byId.has(e.id)) byId.set(e.id, e);
  const all = [...byId.values()];
  const real = all.filter((e) => !e.fire);
  const out = all.filter((e) => !e.fire || !real.some((h) => h.ruleId === e.ruleId && Math.abs(h.ts - e.ts) < 180000));
  return out.sort((a, b) => b.ts - a.ts).slice(0, 800);
}

/** Live subscription to both topics via SSE with manual reconnect + since. */
export class Live {
  private es: EventSource | null = null;
  private since = '';
  private seen = new Set<string>();
  private timer: any = null;
  private stopped = false;
  private backoff = 1000;
  constructor(private p: Pair, private onMsg: (m: NtfyMsg) => void, private onState: (s: 'live' | 'connecting' | 'offline') => void) {
    // unix seconds; duplicates on reconnect are harmless (deduped by id / ts upstream)
    this.since = String(Math.floor(Date.now() / 1000) - 5);
  }
  start() { this.stopped = false; this.connect(); }
  stop() { this.stopped = true; clearTimeout(this.timer); this.es?.close(); this.es = null; }
  private connect() {
    if (this.stopped) return;
    this.onState('connecting');
    const topics = `${encodeURIComponent(this.p.r)},${encodeURIComponent(this.p.e)}`;
    const url = `${NTFY}/${topics}/sse${this.since ? `?since=${encodeURIComponent(this.since)}` : ''}`;
    const es = new EventSource(url);
    this.es = es;
    es.onopen = () => { this.backoff = 1000; this.onState('live'); };
    es.onmessage = (ev) => {
      try {
        const m = JSON.parse(ev.data);
        if (m.event !== 'message' || this.seen.has(m.id)) return;
        this.seen.add(m.id);
        this.since = String(Math.max(0, m.time - 120));
        this.onMsg(m);
      } catch { /* ignore */ }
    };
    es.onerror = () => {
      es.close();
      if (this.es === es) this.es = null;
      if (this.stopped) return;
      this.onState('offline');
      clearTimeout(this.timer);
      this.timer = setTimeout(() => this.connect(), this.backoff);
      this.backoff = Math.min(this.backoff * 2, 30000);
    };
  }
}

/** Plain (non E2/S2, non attachment) ntfy message = readable push: shown as a notification only, never parsed. */
export function isPlainPush(m: NtfyMsg): boolean {
  return !!m.message && !isSecure(m.message) && !isAttachmentBody(m);
}
