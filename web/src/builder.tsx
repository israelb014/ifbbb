import { useMemo, useState } from 'preact/hooks';
import type { ActionDef, Category, Params, Rule, Step, TriggerDef, Conditions } from './types';
import { actions, action as actionDef, cat, categories, defaultParams, fieldVisible, summarize, trigger as triggerDef, triggers } from './catalog';
import { FieldsForm, WeekdayChips } from './fields';
import { Icon } from './icons';
import { uuid } from './util';

type Stage =
  | { k: 'main' }
  | { k: 'cats'; kind: 't' | 'a'; idx: number }
  | { k: 'items'; kind: 't' | 'a'; idx: number; cat: string }
  | { k: 'fields'; kind: 't' | 'a'; idx: number; type: string; params: Params };

export const CLOUD_DELAY = 'טריגרים בענן עשויים לפעול באיחור של עד כ־15 דקות';

export function newRule(): Rule {
  const now = Date.now();
  return { id: uuid(), name: '', enabled: true, trigger: { type: '', params: {} }, conditions: {}, actions: [], createdAt: now, updatedAt: now, lastRunAt: null, runCount: 0 };
}

const cloudTriggers = triggers.filter((t) => t.where === 'cloud');

function catsFor(kind: 't' | 'a'): (Category & { count: number; first: string })[] {
  const list: (TriggerDef | ActionDef)[] = kind === 't' ? cloudTriggers : actions;
  return categories
    .map((c) => {
      const items = list.filter((x) => x.cat === c.id);
      return { ...c, count: items.length, first: items[0]?.label || '' };
    })
    .filter((c) => c.count > 0);
}

export function autoName(r: Rule): string {
  const t = triggerDef(r.trigger.type);
  const a = r.actions[0] && actionDef(r.actions[0].type);
  if (!t) return '';
  return a ? `${t.label} — ${a.label}` : t.label;
}

export function isValidStep(fields: { key: string; optional?: boolean; type: string; showIf?: string }[], params: Params) {
  return fields.every((f) => f.optional || f.type === 'switch' || !fieldVisible(f as any, params) || (params[f.key] ?? '').trim() !== '');
}

export function Builder({ initial, onClose, onSave }: { initial: Rule; onClose: () => void; onSave: (r: Rule) => Promise<boolean> }) {
  const [rule, setRule] = useState<Rule>(() => JSON.parse(JSON.stringify(initial)));
  const [stack, setStack] = useState<Stage[]>([{ k: 'main' }]);
  const [dir, setDir] = useState<'fwd' | 'back'>('fwd');
  const [condOpen, setCondOpen] = useState(() => {
    const c = initial.conditions || {};
    return !!(c.hoursFrom || c.weekdays || c.cooldownMin || c.wifiSsid || c.batteryAbove);
  });
  const [saving, setSaving] = useState(false);
  const stage = stack[stack.length - 1];
  const isNew = !initial.trigger.type;

  const push = (s: Stage) => { setDir('fwd'); setStack([...stack, s]); };
  const pop = () => { setDir('back'); if (stack.length > 1) setStack(stack.slice(0, -1)); else onClose(); };
  const toMain = () => { setDir('back'); setStack([{ k: 'main' }]); };

  const tdef = triggerDef(rule.trigger.type);
  const ingredients = tdef?.ingredients || [];

  const openPicker = (kind: 't' | 'a', idx: number) => {
    const existing: Step | undefined = kind === 't' ? (rule.trigger.type ? rule.trigger : undefined) : rule.actions[idx];
    if (existing) push({ k: 'fields', kind, idx, type: existing.type, params: { ...existing.params } });
    else push({ k: 'cats', kind, idx });
  };

  const pickCat = (kind: 't' | 'a', idx: number, c: string) => {
    const list = (kind === 't' ? cloudTriggers : actions).filter((x) => x.cat === c);
    if (list.length === 1) pickItem(kind, idx, list[0].id);
    else push({ k: 'items', kind, idx, cat: c });
  };
  const pickItem = (kind: 't' | 'a', idx: number, type: string) => {
    const def = kind === 't' ? triggerDef(type) : actionDef(type);
    push({ k: 'fields', kind, idx, type, params: defaultParams(def?.fields || []) });
  };

  const commitStep = (s: Extract<Stage, { k: 'fields' }>) => {
    const step = { type: s.type, params: s.params };
    if (s.kind === 't') setRule({ ...rule, trigger: step });
    else {
      const acts = [...rule.actions];
      acts[s.idx] = step;
      setRule({ ...rule, actions: acts });
    }
    toMain();
  };

  const removeAction = (i: number) => setRule({ ...rule, actions: rule.actions.filter((_, j) => j !== i) });
  const setCond = (c: Partial<Conditions>) => setRule({ ...rule, conditions: { ...rule.conditions, ...c } });

  const canSave = !!tdef && rule.actions.length > 0;
  const save = async () => {
    if (!canSave || saving) return;
    setSaving(true);
    const c = { ...rule.conditions };
    const clean: Conditions = {
      hoursFrom: c.hoursFrom || null, hoursTo: c.hoursFrom ? c.hoursTo || null : null,
      weekdays: c.weekdays && c.weekdays.length && c.weekdays.length < 7 ? c.weekdays : null,
      wifiSsid: c.wifiSsid || null, batteryAbove: c.batteryAbove || null, cooldownMin: c.cooldownMin || null,
    };
    const ok = await onSave({ ...rule, name: rule.name.trim() || autoName(rule), conditions: clean, updatedAt: Date.now() });
    setSaving(false);
    if (ok) onClose();
  };

  // ---------- header ----------
  let title = isNew ? 'יישומון חדש' : 'עריכת יישומון';
  if (stage.k === 'cats') title = stage.kind === 't' ? 'אם — בחר טריגר בענן' : 'אז — בחר פעולה';
  if (stage.k === 'items') title = cat(stage.cat).label;
  if (stage.k === 'fields') title = stage.kind === 't' ? 'הגדרת הטריגר' : 'הגדרת הפעולה';

  let body: any = null;
  let footer: any = null;

  if (stage.k === 'main') {
    const tc = tdef ? cat(tdef.cat) : null;
    body = (
      <div>
        <div class="field">
          <label>שם היישומון</label>
          <input class="input" value={rule.name} placeholder={autoName(rule) || 'למשל: גשם מחר — פוש'} onInput={(e: any) => setRule({ ...rule, name: e.currentTarget.value })} />
        </div>

        <button type="button" class={'ifblock' + (tdef ? '' : ' empty-b')} style={tc ? { '--c': tc.color } as any : undefined} onClick={() => openPicker('t', 0)}>
          <span class="word">אם</span>
          {tdef ? (
            <>
              <span class="info"><b>{tdef.label}</b><span>{summarize(tdef.fields, rule.trigger.params) || tdef.desc || ''}</span></span>
              <span class="bigic"><Icon name={tc!.icon} size={28} /></span>
            </>
          ) : (
            <>
              <span class="info"><b>בחר טריגר</b><span>מזג אוויר, RSS, שבת, מחירים ועוד — רץ בענן</span></span>
              <span class="plus"><Icon name="plus" size={28} /></span>
            </>
          )}
        </button>

        {rule.actions.map((a, i) => {
          const ad = actionDef(a.type);
          const ac = cat(ad?.cat || '');
          return (
            <div key={i}>
              <div class="joint" />
              <div class="ifblock" role="button" tabIndex={0} style={{ '--c': ac.color } as any} onClick={() => openPicker('a', i)}>
                <span class="word">{i === 0 ? 'אז' : 'וגם'}</span>
                <span class="info">
                  <b>{ad?.label || a.type}</b>
                  <span>{ad ? summarize(ad.fields, a.params) : ''}</span>
                  {ad && !ad.cloud && <span class="phone-note"><Icon name="phone" size={13} />יפעל בטלפון כשהאירוע יגיע</span>}
                </span>
                <button type="button" class="rm" aria-label="הסר פעולה" onClick={(e) => { e.stopPropagation(); removeAction(i); }}><Icon name="x" size={18} /></button>
              </div>
            </div>
          );
        })}

        <div class="joint" />
        {rule.actions.length === 0 ? (
          <button type="button" class="ifblock empty-b" onClick={() => openPicker('a', 0)}>
            <span class="word">אז</span>
            <span class="info"><b>בחר פעולה</b><span>פוש למכשירים, התראה בטלפון, Webhook ועוד</span></span>
            <span class="plus"><Icon name="plus" size={28} /></span>
          </button>
        ) : (
          <button type="button" class="addact" onClick={() => openPicker('a', rule.actions.length)}><Icon name="plus" size={20} />הוסף עוד פעולה</button>
        )}

        <button type="button" class={'disclose' + (condOpen ? ' open' : '')} onClick={() => setCondOpen(!condOpen)}>
          <Icon name="filter" size={20} /> תנאים <span class="muted" style={{ fontWeight: 500, fontSize: '14px' }}>(לא חובה)</span>
          <span class="spacer" /><Icon name="chevron_end" class="rot" size={18} />
        </button>
        {condOpen && <ConditionsEditor c={rule.conditions} set={setCond} />}

        <div class="note" style={{ marginTop: '18px' }}><Icon name="cloudclock" size={20} /><span>{CLOUD_DELAY}. פעולות של הטלפון רצות בטלפון כשהאירוע מגיע אליו.</span></div>
      </div>
    );
    footer = (
      <>
        <button class="btn soft" style={{ flex: '0 0 auto' }} onClick={onClose}>ביטול</button>
        <button class="btn primary" disabled={!canSave || saving} onClick={save}>
          {saving ? <Icon name="refresh" class="spin" size={20} /> : <Icon name="check" size={20} />}
          {isNew ? 'הפעל יישומון' : 'שמור שינויים'}
        </button>
      </>
    );
  } else if (stage.k === 'cats') {
    body = (
      <div>
        {stage.kind === 't' && <div class="note" style={{ marginBottom: '16px' }}><Icon name="info" size={20} /><span>בדפדפן אפשר לבחור רק טריגרים שרצים בענן. טריגרים של הטלפון (מיקום, Wi-Fi, התראות) נבנים באפליקציה.</span></div>}
        <div class="catgrid">
          {catsFor(stage.kind).map((c, i) => (
            <button type="button" class="cattile" style={{ '--c': c.color, animationDelay: i * 25 + 'ms' } as any} onClick={() => pickCat(stage.kind, stage.idx, c.id)}>
              <span class="ic"><Icon name={c.icon} size={26} /></span>
              <span>{c.label}<small>{c.count > 1 ? `${c.count} אפשרויות` : c.first}</small></span>
            </button>
          ))}
        </div>
      </div>
    );
  } else if (stage.k === 'items') {
    const c = cat(stage.cat);
    const list: (TriggerDef | ActionDef)[] = (stage.kind === 't' ? cloudTriggers : actions).filter((x) => x.cat === stage.cat);
    body = (
      <div class="itemlist">
        {list.map((x, i) => (
          <button type="button" class="itemrow" style={{ '--c': c.color, animationDelay: i * 30 + 'ms' } as any} onClick={() => pickItem(stage.kind, stage.idx, x.id)}>
            <span class="tile" style={{ '--c': c.color } as any}><Icon name={c.icon} size={22} /></span>
            <span class="tx"><b>{x.label}</b>{x.desc && <span>{x.desc}</span>}</span>
            <Icon name="chevron" class="chev" size={20} />
          </button>
        ))}
      </div>
    );
  } else if (stage.k === 'fields') {
    const def = stage.kind === 't' ? triggerDef(stage.type) : actionDef(stage.type);
    const c = cat(def?.cat || '');
    const setParams = (p: Params) => {
      const ns = { ...stage, params: p };
      setStack([...stack.slice(0, -1), ns]);
    };
    const valid = def ? isValidStep(def.fields, stage.params) : false;
    const existing = stage.kind === 't' ? rule.trigger.type === stage.type : !!rule.actions[stage.idx];
    body = (
      <div>
        <div class="fhead" style={{ '--c': c.color } as any}>
          <span class="tile" style={{ '--c': 'rgba(255,255,255,.2)', boxShadow: 'none' } as any}><Icon name={c.icon} size={24} /></span>
          <span style={{ flex: 1, position: 'relative' }}><b>{def?.label}</b><span>{def?.desc || c.label}</span></span>
          {existing && <button type="button" class="btn small" style={{ background: 'rgba(0,0,0,.2)', color: '#fff', position: 'relative', zIndex: 2 }}
            onClick={() => { setDir('fwd'); setStack([{ k: 'main' }, { k: 'cats', kind: stage.kind, idx: stage.idx }]); }}>החלף</button>}
        </div>
        {stage.kind === 'a' && def && !(def as ActionDef).cloud && (
          <div class="note warn" style={{ marginBottom: '16px' }}><Icon name="phone" size={20} /><span>הפעולה הזו רצה בטלפון: הענן שולח אליו את האירוע והוא מבצע אותה.</span></div>
        )}
        <FieldsForm fields={def?.fields || []} params={stage.params} setParams={setParams} ingredients={stage.kind === 'a' ? ingredients : []} />
      </div>
    );
    footer = (
      <button class="btn primary" disabled={!valid} onClick={() => commitStep(stage)}><Icon name="check" size={20} />{existing ? 'עדכן' : 'הוסף'}</button>
    );
  }

  const key = stack.length + ':' + stage.k;
  return (
    <div class="overlay" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div class="sheet" role="dialog" aria-modal="true">
        <div class="sheet-h">
          <button class="iconbtn ghost" aria-label="חזרה" onClick={pop}><Icon name={stack.length > 1 ? 'chevron_end' : 'x'} /></button>
          <h2>{title}</h2>
        </div>
        <div class="sheet-b">
          <div key={key} class={'stage' + (dir === 'back' ? ' back' : '')}>{body}</div>
        </div>
        {footer && <div class="sheet-f">{footer}</div>}
      </div>
    </div>
  );
}

function ConditionsEditor({ c, set }: { c: Conditions; set: (c: Partial<Conditions>) => void }) {
  const hoursOn = !!c.hoursFrom;
  const daysOn = !!c.weekdays;
  const coolOn = c.cooldownMin != null && c.cooldownMin !== 0;
  const wifiOn = c.wifiSsid != null && c.wifiSsid !== '';
  const batOn = c.batteryAbove != null && c.batteryAbove !== 0;
  return (
    <div>
      <div class="card cond">
        <button type="button" class="crow" style={{ width: '100%', textAlign: 'start' }} onClick={() => set(hoursOn ? { hoursFrom: null, hoursTo: null } : { hoursFrom: '08:00', hoursTo: '22:00' })}>
          <span class="tx"><b>רק בין השעות</b><span>טווח לילה (למשל 22:00–06:00) מותר</span></span>
          <span class={'toggle' + (hoursOn ? ' on' : '')} />
        </button>
        {hoursOn && (
          <div class="cbody row">
            <div><label class="flabel">מ־</label><input class="input ltr" type="time" value={c.hoursFrom || ''} onInput={(e: any) => set({ hoursFrom: e.currentTarget.value })} /></div>
            <div><label class="flabel">עד</label><input class="input ltr" type="time" value={c.hoursTo || ''} onInput={(e: any) => set({ hoursTo: e.currentTarget.value })} /></div>
          </div>
        )}
      </div>
      <div class="card cond">
        <button type="button" class="crow" style={{ width: '100%', textAlign: 'start' }} onClick={() => set({ weekdays: daysOn ? null : [1, 2, 3, 4, 5] })}>
          <span class="tx"><b>רק בימים</b><span>בחר ימים בשבוע</span></span>
          <span class={'toggle' + (daysOn ? ' on' : '')} />
        </button>
        {daysOn && <div class="cbody"><WeekdayChips value={c.weekdays || []} onChange={(d) => set({ weekdays: d })} /></div>}
      </div>
      <div class="card cond">
        <button type="button" class="crow" style={{ width: '100%', textAlign: 'start' }} onClick={() => set({ cooldownMin: coolOn ? null : 60 })}>
          <span class="tx"><b>הפסקה בין הפעלות</b><span>לא לרוץ שוב לפני שעבר זמן</span></span>
          <span class={'toggle' + (coolOn ? ' on' : '')} />
        </button>
        {coolOn && (
          <div class="cbody row" style={{ maxWidth: '260px' }}>
            <input class="input ltr" type="number" min="1" value={String(c.cooldownMin ?? '')} onInput={(e: any) => set({ cooldownMin: Number(e.currentTarget.value) || null })} />
            <span class="muted" style={{ flex: '0 0 auto' }}>דקות</span>
          </div>
        )}
      </div>
      <div class="card cond">
        <button type="button" class="crow" style={{ width: '100%', textAlign: 'start' }} onClick={() => set({ wifiSsid: wifiOn ? null : 'Home' })}>
          <span class="tx"><b>רק כשהטלפון מחובר ל־Wi-Fi</b><span>נבדק רק בטלפון, לפעולות של הטלפון</span></span>
          <span class={'toggle' + (wifiOn ? ' on' : '')} />
        </button>
        {wifiOn && <div class="cbody"><input class="input ltr" value={c.wifiSsid || ''} placeholder="SSID" onInput={(e: any) => set({ wifiSsid: e.currentTarget.value })} /></div>}
      </div>
      <div class="card cond">
        <button type="button" class="crow" style={{ width: '100%', textAlign: 'start' }} onClick={() => set({ batteryAbove: batOn ? null : 30 })}>
          <span class="tx"><b>רק כשהסוללה מעל</b><span>נבדק רק בטלפון, לפעולות של הטלפון</span></span>
          <span class={'toggle' + (batOn ? ' on' : '')} />
        </button>
        {batOn && (
          <div class="cbody row" style={{ maxWidth: '260px' }}>
            <input class="input ltr" type="number" min="1" max="100" value={String(c.batteryAbove ?? '')} onInput={(e: any) => set({ batteryAbove: Number(e.currentTarget.value) || null })} />
            <span class="muted" style={{ flex: '0 0 auto' }}>%</span>
          </div>
        )}
      </div>
    </div>
  );
}
