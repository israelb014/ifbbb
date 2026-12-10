import { useRef, useState } from 'preact/hooks';
import type { Field, Params } from './types';
import { DAY_SHORT, DAY_LONG, fieldVisible } from './catalog';

export const PLACES: [string, string][] = [
  ['רמלה', '31.92624,34.8635'],
  ['תל אביב', '32.0853,34.7818'],
  ['ירושלים', '31.7683,35.2137'],
  ['חיפה', '32.7940,34.9896'],
  ['באר שבע', '31.2518,34.7913'],
  ['מודיעין', '31.8980,35.0104'],
];

export function WeekdayChips({ value, onChange }: { value: number[]; onChange: (v: number[]) => void }) {
  return (
    <div class="chips">
      {DAY_SHORT.map((d, i) => {
        const n = i + 1;
        const on = value.includes(n);
        return (
          <button type="button" class={'chip day' + (on ? ' on' : '')} title={DAY_LONG[i]} aria-pressed={on}
            onClick={() => onChange(on ? value.filter((x) => x !== n) : [...value, n].sort())}>{d}</button>
        );
      })}
    </div>
  );
}

function IngredientChips({ list, onInsert }: { list: [string, string][]; onInsert: (k: string) => void }) {
  if (!list.length) return null;
  return (
    <div class="ings">
      <span>הוסף מרכיב:</span>
      {list.map(([k, l]) => (
        <button type="button" class="chip ing" onMouseDown={(e) => e.preventDefault()} onClick={() => onInsert(k)}>{l}</button>
      ))}
    </div>
  );
}

function TextWithIngredients({ f, value, set, ingredients, showChips, onFocus }: { f: Field; value: string; set: (v: string) => void; ingredients: [string, string][]; showChips: boolean; onFocus: () => void }) {
  const ref = useRef<HTMLInputElement & HTMLTextAreaElement>(null);
  const insert = (k: string) => {
    const el = ref.current;
    const tok = `{{${k}}}`;
    if (!el) return set(value + tok);
    const s = el.selectionStart ?? value.length;
    const e = el.selectionEnd ?? value.length;
    const nv = value.slice(0, s) + tok + value.slice(e);
    set(nv);
    requestAnimationFrame(() => { el.focus(); el.setSelectionRange(s + tok.length, s + tok.length); });
  };
  const ltr = f.type === 'url' || f.type === 'phone';
  const props = {
    ref, class: 'input' + (ltr ? ' ltr' : ''), value,
    placeholder: f.optional ? 'לא חובה' : '',
    onInput: (e: any) => set(e.currentTarget.value),
    onFocus,
  };
  return (
    <>
      {f.type === 'multiline' ? <textarea {...props} rows={3} /> : <input {...props} type={f.type === 'url' ? 'url' : f.type === 'phone' ? 'tel' : 'text'} inputMode={f.type === 'phone' ? 'tel' : undefined} />}
      {f.ingredients && showChips && <IngredientChips list={ingredients} onInsert={insert} />}
    </>
  );
}

function LocationInput({ value, set }: { value: string; set: (v: string) => void }) {
  const [lat = '', lon = '', radius = '150', label = ''] = (value || '').split(',');
  const upd = (i: number, v: string) => {
    const parts = [lat, lon, radius, label];
    parts[i] = v.replace(/,/g, i === 3 ? ' ' : '');
    set(parts.join(','));
  };
  return (
    <div>
      <div class="chips" style={{ marginBottom: '10px' }}>
        {PLACES.map(([n, ll]) => (
          <button type="button" class={'chip' + (`${lat},${lon}` === ll ? ' on' : '')} onClick={() => set(`${ll},${radius || '0'},${n}`)}>{n}</button>
        ))}
      </div>
      <div class="row">
        <div><label class="flabel">קו רוחב</label><input class="input ltr" inputMode="decimal" value={lat} onInput={(e: any) => upd(0, e.currentTarget.value)} /></div>
        <div><label class="flabel">קו אורך</label><input class="input ltr" inputMode="decimal" value={lon} onInput={(e: any) => upd(1, e.currentTarget.value)} /></div>
      </div>
      <div style={{ marginTop: '10px' }}><label class="flabel">שם המקום</label><input class="input" value={label} onInput={(e: any) => upd(3, e.currentTarget.value)} /></div>
    </div>
  );
}

export function FieldInput({ f, params, setParam, ingredients, showChips = true, onFocus = () => {} }: { f: Field; params: Params; setParam: (k: string, v: string) => void; ingredients: [string, string][]; showChips?: boolean; onFocus?: () => void }) {
  const v = params[f.key] ?? '';
  const set = (nv: string) => setParam(f.key, nv);
  switch (f.type) {
    case 'select':
      return (
        <div class="chips">
          {(f.options || []).map(([k, l]) => (
            <button type="button" class={'chip' + (v === k ? ' on' : '')} aria-pressed={v === k} onClick={() => set(k)}>{l}</button>
          ))}
        </div>
      );
    case 'switch':
      return (
        <button type="button" class="row" style={{ justifyContent: 'space-between', width: '100%' }} onClick={() => set(v === 'true' ? 'false' : 'true')}>
          <span style={{ flex: '1', textAlign: 'start' }}>{v === 'true' ? 'פעיל' : 'כבוי'}</span>
          <span class={'toggle' + (v === 'true' ? ' on' : '')} style={{ flex: '0 0 54px' }} />
        </button>
      );
    case 'weekdays':
      return <WeekdayChips value={v.split(',').filter(Boolean).map(Number)} onChange={(d) => set(d.join(','))} />;
    case 'time':
      return <input class="input ltr" type="time" value={v} onInput={(e: any) => set(e.currentTarget.value)} style={{ maxWidth: '180px' }} />;
    case 'date':
      return <input class="input ltr" type="date" value={v} onInput={(e: any) => set(e.currentTarget.value)} style={{ maxWidth: '220px' }} />;
    case 'number':
      return <input class="input ltr" type="number" inputMode="decimal" step="any" value={v} onInput={(e: any) => set(e.currentTarget.value)} style={{ maxWidth: '180px' }} />;
    case 'location':
      return <LocationInput value={v} set={set} />;
    case 'app':
      return (
        <div>
          <input class="input ltr" placeholder="com.example.app" value={v} onInput={(e: any) => { set(e.currentTarget.value); }} />
          <input class="input" style={{ marginTop: '8px' }} placeholder="שם לתצוגה" value={params[f.key + '_label'] || ''} onInput={(e: any) => setParam(f.key + '_label', e.currentTarget.value)} />
        </div>
      );
    default:
      return <TextWithIngredients f={f} value={v} set={set} ingredients={ingredients} showChips={showChips} onFocus={onFocus} />;
  }
}

export function FieldsForm({ fields, params, setParams, ingredients = [] }: { fields: Field[]; params: Params; setParams: (p: Params) => void; ingredients?: [string, string][] }) {
  const setParam = (k: string, v: string) => setParams({ ...params, [k]: v });
  const vis = fields.filter((f) => fieldVisible(f, params));
  const [focus, setFocus] = useState<string>(() => vis.find((f) => f.ingredients)?.key || '');
  if (!vis.length) return <p class="muted" style={{ margin: '4px' }}>אין מה להגדיר כאן — אפשר להמשיך.</p>;
  return (
    <div>
      {vis.map((f) => (
        <div class="field" key={f.key}>
          <label>{f.label}</label>
          <FieldInput f={f} params={params} setParam={setParam} ingredients={ingredients} showChips={focus === f.key} onFocus={() => setFocus(f.key)} />
        </div>
      ))}
    </div>
  );
}
