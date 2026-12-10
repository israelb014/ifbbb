import { encryptJson, isEncrypted, tryDecrypt, decryptJson } from './crypto';
import type { Pair } from './pair';
import type { ButtonRef, HistoryEntry, Rule, RulesEnvelope } from './types';
import { fromName, uuid } from './util';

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
  if (isEncrypted(m.message) || !a?.url) return false;
  return a.url.startsWith(NTFY + '/file/') && (a.name === 'attachment.txt' || (m.message || '').startsWith('You received a file'));
}
/** Returns the E1 wire string of a message (inline or from its attachment), or null. */
export async function encBody(m: NtfyMsg): Promise<string | null> {
  if (isEncrypted(m.message)) return m.message!.trim();
  if (!isAttachmentBody(m)) return null;
  const url = m.attachment!.url;
  let p = attCache.get(url);
  if (!p) {
    p = fetch(url, { cache: 'no-store' })
      .then((r) => (r.ok ? r.text() : null))
      .then((t) => (t && isEncrypted(t) ? t.trim() : null))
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
    return isEncrypted(t) ? t : null;
  } catch { return null; }
}

export const EMPTY_ENV: RulesEnvelope = { v: 1, type: 'rules', ts: 0, rules: [], buttons: [] };

function normEnv(e: any): RulesEnvelope | null {
  if (!e || e.type !== 'rules' || !Array.isArray(e.rules)) return null;
  return { v: 1, type: 'rules', ts: Number(e.ts) || 0, from: e.from, rules: e.rules.map(normRule), buttons: Array.isArray(e.buttons) ? e.buttons : [] };
}

export function normRule(r: any): Rule {
  return {
    id: String(r.id || uuid()), name: String(r.name || ''), enabled: r.enabled !== false,
    trigger: { type: r.trigger?.type || '', params: { ...(r.trigger?.params || {}) } },
    conditions: { ...(r.conditions || {}) },
    actions: Array.isArray(r.actions) ? r.actions.map((a: any) => ({ type: a.type, params: { ...(a.params || {}) } })) : [],
    createdAt: Number(r.createdAt) || 0, updatedAt: Number(r.updatedAt) || 0,
    lastRunAt: r.lastRunAt ?? null, runCount: Number(r.runCount) || 0,
  };
}

export interface RulesLoad { env: RulesEnvelope; source: 'repo' | 'ntfy' | 'none'; errors: string[] }

/** Newest of cloud/rules.enc and the newest decryptable "rules" envelope on the rules topic. */
export async function loadRules(p: Pair): Promise<RulesLoad> {
  const errors: string[] = [];
  const [rawRes, ntfyRes] = await Promise.allSettled([
    fetchRaw('rules.enc').then((t) => (t ? tryDecrypt(p.k, t) : null)),
    poll(p.r, 'all'),
  ]);
  let best: RulesEnvelope | null = null;
  let source: RulesLoad['source'] = 'none';
  if (rawRes.status === 'fulfilled') {
    const e = normEnv(rawRes.value);
    if (e) { best = e; source = 'repo'; }
  }
  if (ntfyRes.status === 'fulfilled') {
    for (const m of ntfyRes.value) {
      const body = await encBody(m);
      if (!body) continue;
      const e = normEnv(await tryDecrypt(p.k, body));
      if (e && (!best || e.ts > best.ts)) { best = e; source = 'ntfy'; }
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

export async function publishRules(p: Pair, rules: Rule[], buttons: ButtonRef[]): Promise<RulesEnvelope> {
  const env: RulesEnvelope = { v: 1, type: 'rules', ts: Date.now(), from: fromName(), rules, buttons };
  await publish(p.r, await encryptJson(p.k, env));
  return env;
}

export async function publishButton(p: Pair, ruleId: string): Promise<void> {
  const msg = { type: 'button', id: uuid(), ts: Date.now(), ruleId, from: fromName() };
  await publish(p.e, await encryptJson(p.k, msg));
}

/** Converts a decrypted events-topic object into a history entry (or null). */
export function eventToEntry(o: any, fallbackTs: number): HistoryEntry | null {
  if (!o || typeof o !== 'object') return null;
  if (o.type === 'history' && o.entry) {
    const e = o.entry;
    return {
      id: String(e.id || o.id), ts: Number(e.ts || o.ts || fallbackTs), ruleId: e.ruleId || '', ruleName: e.ruleName || '',
      device: e.device || 'cloud', trigger: e.trigger || '', triggerLabel: e.triggerLabel || '',
      actions: Array.isArray(e.actions) ? e.actions : [], ok: e.ok !== false, error: e.error ?? null, test: !!e.test,
    };
  }
  if (o.type === 'fire') {
    return {
      id: String(o.id), ts: Number(o.ts || fallbackTs), ruleId: o.ruleId || '', ruleName: o.ruleName || '', device: 'cloud',
      trigger: o.trigger || '', triggerLabel: '', actions: [], ok: true, error: null, fire: true,
    };
  }
  return null;
}

export async function loadHistoryRepo(p: Pair): Promise<HistoryEntry[]> {
  const t = await fetchRaw('history.enc');
  if (!t) return [];
  try {
    const d = await decryptJson<{ entries: HistoryEntry[] }>(p.k, t);
    return Array.isArray(d.entries) ? d.entries.map((e) => ({ ...e, ok: e.ok !== false, actions: e.actions || [] })) : [];
  } catch { return []; }
}

export async function loadHistoryRecent(p: Pair): Promise<{ entries: HistoryEntry[]; lastId: string }> {
  const msgs = await poll(p.e, '12h');
  const entries: HistoryEntry[] = [];
  for (const m of msgs) {
    const body = await encBody(m);
    if (!body) continue;
    const e = eventToEntry(await tryDecrypt(p.k, body), m.time * 1000);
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
