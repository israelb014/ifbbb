// v2 protocol logic (pure, no network): which messages the web adopts / displays, and what it publishes.
import { open, seal } from './crypto2';
import type { Ctx } from './pair';
import type { ButtonRef, HistoryEntry, Rule, RulesEnvelope } from './types';
import { fromName, uuid } from './util';

export const EMPTY_ENV: RulesEnvelope = { v: 2, type: 'rules', id: '', ts: 0, rules: [], buttons: [] };

export function normRule(r: any): Rule {
  return {
    id: String(r?.id || uuid()), name: String(r?.name || ''), enabled: r?.enabled !== false,
    trigger: { type: r?.trigger?.type || '', params: { ...(r?.trigger?.params || {}) } },
    conditions: { ...(r?.conditions || {}) },
    actions: Array.isArray(r?.actions) ? r.actions.map((a: any) => ({ type: a?.type, params: { ...(a?.params || {}) } })) : [],
    createdAt: Number(r?.createdAt) || 0, updatedAt: Number(r?.updatedAt) || 0,
    lastRunAt: r?.lastRunAt ?? null, runCount: Number(r?.runCount) || 0,
  };
}

function normEnv(e: any): RulesEnvelope | null {
  if (!e || typeof e !== 'object' || e.type !== 'rules' || !Array.isArray(e.rules)) return null;
  return {
    v: 2, type: 'rules', id: String(e.id || ''), ts: Number(e.ts) || 0, from: e.from,
    rules: e.rules.map(normRule),
    buttons: Array.isArray(e.buttons) ? e.buttons.filter((b: any) => b && b.id).map((b: any) => ({ id: String(b.id), name: String(b.name || '') })) : [],
  };
}

/**
 * Opens a rules envelope. `signers` restricts who may have signed it (kids); default = all trusted
 * (cloud, device, this web). Returns null for anything forged / untrusted / not addressed to this web.
 */
export function openRules(ctx: Ctx, wire: string, signers?: string[]): RulesEnvelope | null {
  const r = open(wire, ctx.trusted, ctx.me);
  if (!r.ok || (signers && !signers.includes(r.signerKid))) return null;
  return normEnv(r.obj);
}

/** cloud/rules.enc must be signed by the cloud. */
export const openRulesFile = (ctx: Ctx, wire: string) => openRules(ctx, wire, [ctx.cloudKid]);

/** Newest valid rules set among candidates (null if none is acceptable). */
export function adoptRules(ctx: Ctx, wires: string[], current: RulesEnvelope | null = null): RulesEnvelope | null {
  let best = current;
  for (const w of wires) {
    const e = openRules(ctx, w);
    if (e && (!best || e.ts > best.ts)) best = e;
  }
  return best;
}

export function sealRules(ctx: Ctx, rules: Rule[], buttons: ButtonRef[], ts = Date.now()): { env: RulesEnvelope; wire: string } {
  const env: RulesEnvelope = { v: 2, type: 'rules', id: uuid(), ts, from: fromName(), rules, buttons };
  return { env, wire: seal(env, ctx.signer, ctx.rulesRecipients) };
}

/** `button` goes to the device only. */
export function sealButton(ctx: Ctx, ruleId: string, ts = Date.now()): string {
  return seal({ type: 'button', id: uuid(), ts, ruleId, from: fromName() }, ctx.signer, [ctx.pair.de]);
}

/** Converts an events-topic object into a history entry (display only), or null. */
export function eventToEntry(o: any, fallbackTs: number): HistoryEntry | null {
  if (!o || typeof o !== 'object') return null;
  if (o.type === 'history' && o.entry && typeof o.entry === 'object') {
    const e = o.entry;
    return {
      id: String(e.id || o.id), ts: Number(e.ts || o.ts || fallbackTs), ruleId: String(e.ruleId || ''), ruleName: String(e.ruleName || ''),
      device: String(e.device || 'cloud'), trigger: String(e.trigger || ''), triggerLabel: String(e.triggerLabel || ''),
      actions: Array.isArray(e.actions) ? e.actions.map(String) : [], ok: e.ok !== false, error: e.error == null ? null : String(e.error), test: !!e.test,
    };
  }
  if (o.type === 'fire') {
    return {
      id: String(o.id), ts: Number(o.ts || fallbackTs), ruleId: String(o.ruleId || ''), ruleName: String(o.ruleName || ''), device: 'cloud',
      trigger: String(o.trigger || ''), triggerLabel: '', actions: [], ok: true, error: null, fire: true,
    };
  }
  return null;
}

/** history / fire events signed by cloud, device or this web. Anything else is ignored. */
export function openEvent(ctx: Ctx, wire: string, fallbackTs: number): HistoryEntry | null {
  const r = open(wire, ctx.trusted, ctx.me);
  return r.ok ? eventToEntry(r.obj, fallbackTs) : null;
}

/** cloud/history.enc must be signed by the cloud. */
export function openHistoryFile(ctx: Ctx, wire: string): HistoryEntry[] {
  const r = open<{ entries?: any[] }>(wire, ctx.trusted, ctx.me);
  if (!r.ok || r.signerKid !== ctx.cloudKid || !Array.isArray(r.obj?.entries)) return [];
  return r.obj.entries.map((e) => eventToEntry({ type: 'history', entry: e }, 0)).filter((e): e is HistoryEntry => !!e);
}
