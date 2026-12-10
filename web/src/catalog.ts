import catalogJson from '../../shared/catalog.json';
import templatesJson from '../../shared/templates.json';
import type { ActionDef, Category, Field, Params, TriggerDef, Template, Rule } from './types';

export const categories = catalogJson.categories as Category[];
export const triggers = catalogJson.triggers as unknown as TriggerDef[];
export const actions = catalogJson.actions as unknown as ActionDef[];
export const templates = (templatesJson.templates as unknown as Template[]);

const catMap = new Map(categories.map((c) => [c.id, c]));
const trMap = new Map(triggers.map((t) => [t.id, t]));
const acMap = new Map(actions.map((a) => [a.id, a]));

export const FALLBACK_CAT: Category = { id: '?', label: '', color: '#7A8599', icon: 'zap' };
export const cat = (id: string) => catMap.get(id) || FALLBACK_CAT;
export const trigger = (id: string) => trMap.get(id);
export const action = (id: string) => acMap.get(id);
export const triggerCat = (id: string) => cat(trigger(id)?.cat || '');
export const actionCat = (id: string) => cat(action(id)?.cat || '');
export const isCloudTrigger = (id: string) => trigger(id)?.where === 'cloud';
export const isCloudRule = (r: Rule) => isCloudTrigger(r.trigger?.type);
export const cloudTemplates = templates.filter((t) => isCloudTrigger(t.rule.trigger.type));

export function fieldVisible(f: Field, params: Params): boolean {
  if (!f.showIf) return true;
  const m = /^(\w+)(!=|=)(.*)$/.exec(f.showIf);
  if (!m) return true;
  const v = params[m[1]] ?? '';
  return m[2] === '=' ? v === m[3] : v !== m[3];
}

export function defaultParams(fields: Field[]): Params {
  const p: Params = {};
  for (const f of fields) {
    if (f.default !== undefined) p[f.key] = f.default;
    else if (f.type === 'select' && f.options?.length) p[f.key] = f.options[0][0];
    else if (f.type === 'switch') p[f.key] = 'false';
    else p[f.key] = '';
  }
  return p;
}

export const DAY_SHORT = ['א', 'ב', 'ג', 'ד', 'ה', 'ו', 'ש'];
export const DAY_LONG = ['ראשון', 'שני', 'שלישי', 'רביעי', 'חמישי', 'שישי', 'שבת'];

/** Short Hebrew summary of a step's params for cards. */
export function summarize(fields: Field[], params: Params): string {
  const parts: string[] = [];
  for (const f of fields) {
    if (!fieldVisible(f, params)) continue;
    const v = params[f.key];
    if (v === undefined || v === '') continue;
    if (f.type === 'select') parts.push(f.options?.find((o) => o[0] === v)?.[1] || v);
    else if (f.type === 'weekdays') parts.push(v.split(',').filter(Boolean).map((d) => DAY_SHORT[+d - 1] || '').join(' '));
    else if (f.type === 'location') parts.push(v.split(',')[3] || v.split(',').slice(0, 2).join(','));
    else if (f.type === 'switch') { if (v === 'true') parts.push(f.label); }
    else if (f.type === 'app') parts.push(params[f.key + '_label'] || v);
    else if (f.type === 'multiline' || f.type === 'text' || f.type === 'url') parts.push(v.length > 34 ? v.slice(0, 32) + '…' : v);
    else parts.push(v);
  }
  return parts.join(' · ');
}
