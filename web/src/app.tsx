import { useCallback, useEffect, useMemo, useRef, useState } from 'preact/hooks';
import type { HistoryEntry, Rule, RulesEnvelope } from './types';
import { clearPair, dropOldPair, loadPair, makeCtx, savePair, OLD_CODE_ERR, type Ctx, type Pair } from './pair';
import { Live, encBody, isPlainPush, loadHistoryRecent, loadHistoryRepo, loadRules, mergeHistory, publishButton, publishRules, type NtfyMsg } from './ntfy';
import { EMPTY_ENV, adoptRules, openEvent } from './proto';
import { action as actionDef, actionCat, cat, cloudTemplates, isCloudRule, summarize, trigger as triggerDef, triggerCat } from './catalog';
import { Icon, Logo, Ring } from './icons';
import { Builder, CLOUD_DELAY, newRule, autoName } from './builder';
import { UpdateBanner } from './updater';
import { VERSION, clock, dayLabel, isTauri, relTime, uuid } from './util';

type Tab = 'rules' | 'buttons' | 'history' | 'templates' | 'settings';
type Theme = 'dark' | 'light';
type Toast = { id: number; text: string; kind: 'ok' | 'err' | 'info' };

const THEME_LS = 'ifbbb.theme';
function applyTheme(t: Theme) {
  document.documentElement.dataset.theme = t;
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', t === 'dark' ? '#0B0D12' : '#F5F6FA');
}

export function App() {
  const [theme, setTheme] = useState<Theme>(() => (localStorage.getItem(THEME_LS) as Theme) || 'dark');
  const [hadOld] = useState<boolean>(() => dropOldPair());
  const [pair, setPair] = useState<Pair | null>(() => loadPair());
  useEffect(() => { applyTheme(theme); localStorage.setItem(THEME_LS, theme); }, [theme]);
  const toggleTheme = () => setTheme(theme === 'dark' ? 'light' : 'dark');
  if (!pair) return <PairScreen onPaired={setPair} hadOld={hadOld} theme={theme} toggleTheme={toggleTheme} />;
  return <Shell pair={pair} theme={theme} toggleTheme={toggleTheme} onUnpair={() => { clearPair(); setPair(null); }} />;
}

/* ================= pairing ================= */
function PairScreen({ onPaired, hadOld, theme, toggleTheme }: { onPaired: (p: Pair) => void; hadOld: boolean; theme: Theme; toggleTheme: () => void }) {
  const [code, setCode] = useState('');
  const [err, setErr] = useState(hadOld ? OLD_CODE_ERR : '');
  const [shake, setShake] = useState(false);
  const submit = (e?: Event) => {
    e?.preventDefault();
    try {
      onPaired(savePair(code));
    } catch (ex: any) {
      setErr(ex?.message || 'קוד לא תקין');
      setShake(true);
      setTimeout(() => setShake(false), 450);
    }
  };
  const paste = async () => {
    try { const t = await navigator.clipboard.readText(); setCode(t.trim()); setErr(''); } catch { /* denied */ }
  };
  return (
    <div class="pairwrap">
      <button class="iconbtn" style={{ position: 'fixed', top: '16px', insetInlineEnd: '16px' }} onClick={toggleTheme} aria-label="ערכת צבעים">
        <Icon name={theme === 'dark' ? 'sun' : 'moon'} size={20} />
      </button>
      <form class={'card paircard' + (shake ? ' shake' : '')} onSubmit={submit}>
        <span class="logo-big"><Logo size={84} /></span>
        <h1>ifbbb</h1>
        <p class="lead">אם זה — אז זה. היישומונים שלך, בטלפון ובענן.<br />כדי להתחיל, חבר את הדפדפן לאפליקציה בטלפון.</p>
        <ol class="steps">
          <li><span class="n">1</span><span>בטלפון: הגדרות ← חבר מכשיר</span></li>
          <li><span class="n">2</span><span>העתק את קוד החיבור</span></li>
          <li><span class="n">3</span><span>הדבק אותו כאן</span></li>
        </ol>
        <textarea class="input" placeholder="IFBBB2-..." value={code} spellcheck={false} autoComplete="off"
          onInput={(e: any) => { setCode(e.currentTarget.value); setErr(''); }} aria-label="קוד חיבור" />
        <div class="pair-err">{err}</div>
        <div class="row" style={{ marginTop: '6px' }}>
          <button type="button" class="btn soft" style={{ flex: '0 0 auto' }} onClick={paste}><Icon name="clipboard" size={20} />הדבק</button>
          <button type="submit" class="btn primary" disabled={!code.trim()}><Icon name="device_link" size={20} />חבר</button>
        </div>
        <p class="muted" style={{ fontSize: '12.5px', lineHeight: 1.6, margin: '18px 0 0' }}>
          <Icon name="shield" size={14} /> הקוד נשמר רק בדפדפן הזה. כל המידע מוצפן וחתום מקצה לקצה.
        </p>
        <div class="footer">ifbbb {VERSION}</div>
      </form>
    </div>
  );
}

/* ================= shell ================= */
function Shell({ pair: pairCode, theme, toggleTheme, onUnpair }: { pair: Pair; theme: Theme; toggleTheme: () => void; onUnpair: () => void }) {
  const pair: Ctx = useMemo(() => makeCtx(pairCode), [pairCode]);
  const [tab, setTab] = useState<Tab>(() => (location.hash.slice(1) as Tab) || 'rules');
  const [env, setEnv] = useState<RulesEnvelope>(EMPTY_ENV);
  const [loading, setLoading] = useState(true);
  const [loadErr, setLoadErr] = useState(false);
  const [history, setHistory] = useState<HistoryEntry[]>([]);
  const [histLoading, setHistLoading] = useState(true);
  const [fresh, setFresh] = useState<Set<string>>(new Set());
  const [live, setLive] = useState<'live' | 'connecting' | 'offline'>('connecting');
  const [editing, setEditing] = useState<Rule | null>(null);
  const [confirm, setConfirm] = useState<{ title: string; text: string; ok: string; run: () => void } | null>(null);
  const [toasts, setToasts] = useState<Toast[]>([]);
  const envRef = useRef(env);
  envRef.current = env;

  const toast = useCallback((text: string, kind: Toast['kind'] = 'ok') => {
    const id = Date.now() + Math.random();
    setToasts((t) => [...t, { id, text, kind }]);
    setTimeout(() => setToasts((t) => t.filter((x) => x.id !== id)), 3200);
  }, []);

  useEffect(() => { location.hash = tab; window.scrollTo({ top: 0 }); }, [tab]);

  const refresh = useCallback(async () => {
    setLoading(true);
    setHistLoading(true);
    const r = await loadRules(pair);
    setEnv((cur) => (r.env.ts >= cur.ts ? r.env : cur));
    setLoadErr(r.errors.length > 0 && r.source === 'none');
    setLoading(false);
    const [repo, recent] = await Promise.all([
      loadHistoryRepo(pair).catch(() => []),
      loadHistoryRecent(pair).catch(() => ({ entries: [], lastId: '' })),
    ]);
    setHistory((cur) => mergeHistory(cur, recent.entries, repo));
    setHistLoading(false);
  }, [pair]);

  useEffect(() => { refresh(); }, [refresh]);

  // live stream (both topics)
  useEffect(() => {
    const onMsg = async (m: NtfyMsg) => {
      const body = await encBody(m);
      if (m.topic === pair.pair.r) {
        if (!body) return;
        const e = adoptRules(pair, [body], envRef.current);
        if (e && e !== envRef.current) setEnv(e);
        return;
      }
      if (m.topic !== pair.pair.e) return;
      if (body) {
        const entry = openEvent(pair, body, m.time * 1000);
        if (entry) {
          setHistory((cur) => mergeHistory([entry], cur));
          setFresh((f) => new Set(f).add(entry.id));
        }
      } else if (isPlainPush(m) && 'Notification' in window && Notification.permission === 'granted') {
        const opts: any = { body: m.message, icon: './icons/icon-192.png', tag: m.id, data: { click: m.click || '' }, ...(m.attachment?.url ? { image: m.attachment.url } : {}) };
        const viaSw = () => navigator.serviceWorker?.getRegistration().then((r) => r?.showNotification(m.title || 'ifbbb', opts));
        try {
          const n = new Notification(m.title || 'ifbbb', opts);
          if (m.click) n.onclick = () => window.open(m.click, '_blank');
        } catch { viaSw()?.catch(() => {}); /* mobile Chrome only allows SW notifications */ }
      }
    };
    const l = new Live(pair.pair, onMsg, setLive);
    l.start();
    return () => l.stop();
  }, [pair]);

  const commit = useCallback(async (rules: Rule[], okText: string): Promise<boolean> => {
    const prev = envRef.current;
    const optimistic: RulesEnvelope = { ...prev, rules, ts: Math.max(prev.ts, Date.now()) };
    setEnv(optimistic);
    try {
      const sent = await publishRules(pair, rules, prev.buttons || []);
      setEnv(sent);
      toast(okText, 'ok');
      return true;
    } catch {
      setEnv(prev);
      toast('השליחה נכשלה — בדוק חיבור לאינטרנט', 'err');
      return false;
    }
  }, [pair, toast]);

  const saveRule = (r: Rule) => {
    const exists = env.rules.some((x) => x.id === r.id);
    const rules = exists ? env.rules.map((x) => (x.id === r.id ? r : x)) : [r, ...env.rules];
    return commit(rules, exists ? 'היישומון עודכן' : 'היישומון הופעל');
  };
  const toggleRule = (r: Rule) => commit(env.rules.map((x) => (x.id === r.id ? { ...x, enabled: !x.enabled, updatedAt: Date.now() } : x)), r.enabled ? 'היישומון כובה' : 'היישומון הופעל');
  const duplicate = (r: Rule) => {
    const now = Date.now();
    const copy: Rule = { ...JSON.parse(JSON.stringify(r)), id: uuid(), name: r.name + ' (עותק)', createdAt: now, updatedAt: now, lastRunAt: null, runCount: 0 };
    const i = env.rules.findIndex((x) => x.id === r.id);
    const rules = [...env.rules];
    rules.splice(i + 1, 0, copy);
    commit(rules, 'נוצר עותק');
  };
  const remove = (r: Rule) => setConfirm({
    title: 'למחוק את היישומון?', text: `"${r.name}" יימחק מכל המכשירים.`, ok: 'מחק',
    run: () => commit(env.rules.filter((x) => x.id !== r.id), 'היישומון נמחק'),
  });

  const stats = useMemo(() => {
    const m = new Map<string, { count: number; last: number }>();
    for (const h of history) {
      if (!h.ruleId || h.fire) continue;
      const s = m.get(h.ruleId) || { count: 0, last: 0 };
      s.count++; s.last = Math.max(s.last, h.ts);
      m.set(h.ruleId, s);
    }
    return m;
  }, [history]);

  const tabs: [Tab, string, string][] = [
    ['rules', 'יישומונים', 'zap'],
    ['buttons', 'כפתורים', 'button'],
    ['history', 'היסטוריה', 'history'],
    ['templates', 'תבניות', 'sparkle'],
    ['settings', 'הגדרות', 'settings'],
  ];
  const nav = (cls: string) => (
    <nav class={'nav ' + cls}>
      {tabs.map(([id, label, icon]) => (
        <button class={tab === id ? 'on' : ''} aria-current={tab === id ? 'page' : undefined} onClick={() => setTab(id)}>
          <Icon name={icon} size={22} /><span>{label}</span>
        </button>
      ))}
    </nav>
  );

  return (
    <>
      <header class="topbar">
        <div class="brand"><Logo size={36} /><div>ifbbb<small>{isTauri() ? 'מחשב' : 'אם זה — אז זה'}</small></div></div>
        {nav('topnav')}
        <span class="spacer" />
        <span class={'live ' + (live === 'live' ? 'on' : live === 'connecting' ? 'wait' : 'off')} title="חיבור חי לענן">
          <i />{live === 'live' ? 'מחובר' : live === 'connecting' ? 'מתחבר' : 'לא מחובר'}
        </span>
        <button class="iconbtn" onClick={toggleTheme} aria-label="ערכת צבעים"><Icon name={theme === 'dark' ? 'sun' : 'moon'} size={20} /></button>
      </header>

      <main>
        <UpdateBanner />
        <div class="view" key={tab}>
          {tab === 'rules' && <RulesView env={env} loading={loading} loadErr={loadErr} stats={stats} onNew={() => setEditing(newRule())}
            onEdit={(r) => setEditing(r)} onToggle={toggleRule} onDup={duplicate} onDel={remove} onRetry={refresh} goTemplates={() => setTab('templates')} />}
          {tab === 'buttons' && <ButtonsView env={env} loading={loading} pair={pair} toast={toast} />}
          {tab === 'history' && <HistoryView history={history} loading={histLoading} fresh={fresh} onRefresh={refresh} />}
          {tab === 'templates' && <TemplatesView env={env} onAdd={(r) => commit([r, ...env.rules], 'התבנית הופעלה')} onEdit={(r) => setEditing(r)} />}
          {tab === 'settings' && <SettingsView pair={pair} theme={theme} toggleTheme={toggleTheme} onRefresh={refresh} toast={toast}
            onUnpair={() => setConfirm({ title: 'לנתק את המכשיר?', text: 'קוד החיבור יימחק מהדפדפן הזה. היישומונים נשארים בטלפון ובענן.', ok: 'נתק', run: onUnpair })} />}
        </div>
        <div class="footer">ifbbb {VERSION} · כל המידע מוצפן מקצה לקצה</div>
      </main>

      {tab === 'rules' && !loading && env.rules.length > 0 && (
        <button class="btn primary fab" onClick={() => setEditing(newRule())}><Icon name="plus" size={22} />יישומון חדש</button>
      )}

      {nav('bottomnav')}

      {editing && <Builder initial={editing} onClose={() => setEditing(null)} onSave={saveRule} />}
      {confirm && (
        <div class="dialog" onClick={(e) => { if (e.target === e.currentTarget) setConfirm(null); }}>
          <div class="card" role="alertdialog">
            <h3>{confirm.title}</h3>
            <p>{confirm.text}</p>
            <div class="row">
              <button class="btn soft" onClick={() => setConfirm(null)}>ביטול</button>
              <button class="btn danger" onClick={() => { confirm.run(); setConfirm(null); }}>{confirm.ok}</button>
            </div>
          </div>
        </div>
      )}
      <div class="toasts" aria-live="polite">
        {toasts.map((t) => (
          <div class={'toast ' + t.kind} key={t.id}><Icon name={t.kind === 'err' ? 'alert' : t.kind === 'ok' ? 'check' : 'info'} size={18} />{t.text}</div>
        ))}
      </div>
    </>
  );
}

/* ================= rules ================= */
function RulesView({ env, loading, loadErr, stats, onNew, onEdit, onToggle, onDup, onDel, onRetry, goTemplates }: {
  env: RulesEnvelope; loading: boolean; loadErr: boolean; stats: Map<string, { count: number; last: number }>;
  onNew: () => void; onEdit: (r: Rule) => void; onToggle: (r: Rule) => void; onDup: (r: Rule) => void; onDel: (r: Rule) => void; onRetry: () => void; goTemplates: () => void;
}) {
  const rules = env.rules;
  const active = rules.filter((r) => r.enabled).length;
  return (
    <div>
      <div class="card hero">
        <Ring value={rules.length ? active / rules.length : 0} size={82} stroke={8} color="var(--ok)">
          <b>{active}</b><small>פעילים</small>
        </Ring>
        <div style={{ flex: 1, minWidth: 0 }}>
          <h1>היישומונים בענן</h1>
          <p>{loading ? 'טוען…' : rules.length ? `${rules.length} יישומונים · עודכן ${relTime(env.ts)}${env.from ? ` מ${fromLabel(env.from)}` : ''}` : 'עוד אין יישומונים בענן'}</p>
          <p style={{ fontSize: '13px' }}><Icon name="cloudclock" size={14} /> {CLOUD_DELAY}</p>
        </div>
      </div>

      {loadErr && (
        <div class="note warn" style={{ marginTop: '14px' }}><Icon name="alert" size={20} />
          <span style={{ flex: 1 }}>לא הצלחתי לטעון מהענן. בדוק חיבור לאינטרנט.</span>
          <button class="btn small soft" onClick={onRetry}>נסה שוב</button>
        </div>
      )}

      <div class="section-h"><h2>הכל</h2><span class="sub">{rules.length ? `${rules.length}` : ''}</span></div>
      {loading && !rules.length ? (
        <div class="grid"><div class="skel" /><div class="skel" /></div>
      ) : rules.length === 0 ? (
        <div class="card empty">
          <div class="tile" style={{ '--c': 'var(--accent)' } as any}><Icon name="zap" size={34} /></div>
          <h3>בוא נבנה יישומון ראשון</h3>
          <p>בחר טריגר בענן — מזג אוויר, שבת, RSS, מחיר — ומה יקרה כשהוא קורה.</p>
          <div class="row" style={{ justifyContent: 'center', flexWrap: 'wrap' }}>
            <button class="btn primary" style={{ flex: '0 0 auto' }} onClick={onNew}><Icon name="plus" size={20} />יישומון חדש</button>
            <button class="btn soft" style={{ flex: '0 0 auto' }} onClick={goTemplates}><Icon name="sparkle" size={20} />מתבנית</button>
          </div>
        </div>
      ) : (
        <div class="grid">
          {rules.map((r, i) => <RuleCard key={r.id} r={r} i={i} stat={stats.get(r.id)} onEdit={onEdit} onToggle={onToggle} onDup={onDup} onDel={onDel} />)}
        </div>
      )}
    </div>
  );
}

function fromLabel(f: string) { return f === 'android' ? 'הטלפון' : f === 'desktop' ? 'המחשב' : f === 'web' ? 'הדפדפן' : f === 'cloud' ? 'הענן' : f; }

function RuleCard({ r, i, stat, onEdit, onToggle, onDup, onDel }: { r: Rule; i: number; stat?: { count: number; last: number }; onEdit: (r: Rule) => void; onToggle: (r: Rule) => void; onDup: (r: Rule) => void; onDel: (r: Rule) => void }) {
  const td = triggerDef(r.trigger.type);
  const tc = triggerCat(r.trigger.type);
  const runs = Math.max(r.runCount || 0, stat?.count || 0);
  const last = Math.max(r.lastRunAt || 0, stat?.last || 0) || null;
  const stop = (fn: () => void) => (e: Event) => { e.stopPropagation(); fn(); };
  const acts = r.actions.slice(0, 3);
  return (
    <div class={'card rule' + (r.enabled ? '' : ' off')} style={{ '--c': tc.color, animationDelay: Math.min(i, 10) * 40 + 'ms' } as any} onClick={() => onEdit(r)}>
      <div class="rule-top">
        <div class="tiles">
          <span class="tile" style={{ '--c': tc.color } as any}><Icon name={tc.icon} size={24} /></span>
          <Icon name="chevron" class="arrow" size={18} />
          {acts.map((a) => { const c = actionCat(a.type); return <span class="tile sm" style={{ '--c': c.color } as any}><Icon name={c.icon} size={18} /></span>; })}
          {r.actions.length > 3 && <span class="badge">+{r.actions.length - 3}</span>}
        </div>
        <span class="spacer" />
        <button class={'toggle' + (r.enabled ? ' on' : '')} role="switch" aria-checked={r.enabled} aria-label={r.enabled ? 'כבה' : 'הפעל'} onClick={stop(() => onToggle(r))} />
      </div>
      <div style={{ position: 'relative' }}>
        <h3>{r.name || autoName(r)}</h3>
        <div class="sum">
          <b style={{ fontWeight: 700 }}>אם</b> {td?.label || r.trigger.type}{td && summarize(td.fields, r.trigger.params) ? ` (${summarize(td.fields, r.trigger.params)})` : ''}
          {' '}<b style={{ fontWeight: 700 }}>אז</b> {r.actions.map((a) => actionDef(a.type)?.label || a.type).join(', ')}
        </div>
      </div>
      <div class="rule-meta">
        <span class="stat"><Icon name="history" size={15} />{relTime(last)}</span>
        <span class="stat"><Icon name="play" size={14} />{runs} הפעלות</span>
        {!isCloudRule(r) && <span class="badge">טלפון</span>}
        <span class="acts">
          <button class="iconbtn" aria-label="ערוך" title="ערוך" onClick={stop(() => onEdit(r))}><Icon name="edit" size={18} /></button>
          <button class="iconbtn" aria-label="שכפל" title="שכפל" onClick={stop(() => onDup(r))}><Icon name="copy" size={18} /></button>
          <button class="iconbtn" aria-label="מחק" title="מחק" onClick={stop(() => onDel(r))}><Icon name="trash" size={18} /></button>
        </span>
      </div>
    </div>
  );
}

/* ================= buttons ================= */
function ButtonsView({ env, loading, pair, toast }: { env: RulesEnvelope; loading: boolean; pair: Ctx; toast: (t: string, k?: Toast['kind']) => void }) {
  const [sent, setSent] = useState<Record<string, number>>({});
  const [busy, setBusy] = useState<string>('');
  const press = async (id: string, name: string) => {
    if (busy) return;
    setBusy(id);
    try {
      await publishButton(pair, id);
      setSent((s) => ({ ...s, [id]: Date.now() }));
      setTimeout(() => setSent((s) => { const n = { ...s }; delete n[id]; return n; }), 2200);
      toast(`נשלח לטלפון: ${name}`, 'ok');
    } catch {
      toast('השליחה נכשלה', 'err');
    } finally { setBusy(''); }
  };
  const buttons = env.buttons || [];
  return (
    <div>
      <div class="card hero">
        <span class="tile" style={{ '--c': '#FF5A6A', width: '64px', height: '64px', borderRadius: '20px' } as any}><Icon name="button" size={32} /></span>
        <div style={{ flex: 1 }}>
          <h1>כפתורים</h1>
          <p>לחיצה כאן מפעילה בטלפון יישומון עם טריגר "לחיצה על כפתור". הטלפון צריך להיות מחובר לאינטרנט.</p>
        </div>
      </div>
      <div class="section-h"><h2>הכפתורים שלך</h2></div>
      {loading && !buttons.length ? (
        <div class="pads"><div class="skel" style={{ aspectRatio: '1', height: 'auto' }} /><div class="skel" style={{ aspectRatio: '1', height: 'auto' }} /></div>
      ) : buttons.length === 0 ? (
        <div class="card empty">
          <div class="tile" style={{ '--c': '#FF5A6A' } as any}><Icon name="button" size={34} /></div>
          <h3>עוד אין כפתורים</h3>
          <p>באפליקציה בטלפון צור יישומון עם הטריגר "לחיצה על כפתור" — והוא יופיע כאן.</p>
        </div>
      ) : (
        <div class="pads">
          {buttons.map((b) => (
            <button class={'card pad' + (sent[b.id] ? ' sent' : '')} key={b.id} onClick={() => press(b.id, b.name)} disabled={busy === b.id}>
              <span class="wave" />
              <span class="knob">{busy === b.id ? <Icon name="refresh" class="spin" size={30} /> : <Icon name={sent[b.id] ? 'check' : 'power'} size={32} stroke={2.4} />}</span>
              <span class="lbl">{b.name}</span>
              <span class="state">{sent[b.id] ? 'נשלח' : ''}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

/* ================= history ================= */
function HistoryView({ history, loading, fresh, onRefresh }: { history: HistoryEntry[]; loading: boolean; fresh: Set<string>; onRefresh: () => void }) {
  const [filter, setFilter] = useState<'all' | 'ok' | 'err'>('all');
  const [notif, setNotif] = useState<string>(() => ('Notification' in window ? Notification.permission : 'unsupported'));
  const now = new Date();
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const runs = history.filter((h) => !h.fire);
  const today = runs.filter((h) => h.ts >= todayStart);
  const week = runs.filter((h) => h.ts >= todayStart - 6 * 86400000);
  const perDay = Array.from({ length: 7 }, (_, d) => week.filter((h) => h.ts >= todayStart - d * 86400000 && h.ts < todayStart - (d - 1) * 86400000).length);
  const maxDay = Math.max(1, ...perDay);
  const okRate = week.length ? week.filter((h) => h.ok).length / week.length : 0;
  const rateColor = !week.length ? 'var(--muted)' : okRate >= .9 ? 'var(--ok)' : okRate >= .7 ? 'var(--warn)' : 'var(--err)';
  const list = history.filter((h) => (filter === 'all' ? true : filter === 'ok' ? h.ok : !h.ok));
  const groups: [string, HistoryEntry[]][] = [];
  for (const h of list.slice(0, 300)) {
    const d = dayLabel(h.ts);
    const g = groups[groups.length - 1];
    if (g && g[0] === d) g[1].push(h); else groups.push([d, [h]]);
  }
  const askNotif = async () => { try { setNotif(await Notification.requestPermission()); } catch { /* */ } };

  return (
    <div>
      <div class="card summary">
        <div class="item">
          <Ring value={today.length / maxDay} size={70} stroke={8}><b>{today.length}</b></Ring>
          <div class="lab"><strong>הפעלות היום</strong>{week.length} השבוע</div>
        </div>
        <div class="item">
          <Ring value={okRate} size={70} stroke={8} color={rateColor}><b>{week.length ? Math.round(okRate * 100) : '—'}{week.length ? <small style={{ fontSize: '11px' }}>%</small> : null}</b></Ring>
          <div class="lab"><strong>הצלחה</strong>ב־7 הימים האחרונים</div>
        </div>
      </div>

      <div class="section-h" style={{ flexWrap: 'wrap' }}>
        <div class="chips">
          {([['all', 'הכל'], ['ok', 'הצלחות'], ['err', 'כשלונות']] as const).map(([k, l]) => (
            <button class={'chip' + (filter === k ? ' on' : '')} onClick={() => setFilter(k)}>{l}</button>
          ))}
        </div>
        <span class="spacer" />
        {notif === 'default' && <button class="btn small soft" onClick={askNotif}><Icon name="bell" size={16} />הצג פושים כהתראות</button>}
        <button class="iconbtn" aria-label="רענן" onClick={onRefresh}><Icon name="refresh" size={18} class={loading ? 'spin' : ''} /></button>
      </div>

      {loading && !history.length ? (
        <div class="hlist"><div class="skel" style={{ height: '74px' }} /><div class="skel" style={{ height: '74px' }} /><div class="skel" style={{ height: '74px' }} /></div>
      ) : !list.length ? (
        <div class="card empty">
          <div class="tile" style={{ '--c': 'var(--accent)' } as any}><Icon name="history" size={34} /></div>
          <h3>{history.length ? 'אין כאן כלום' : 'עוד אין היסטוריה'}</h3>
          <p>{history.length ? 'נסה מסנן אחר.' : 'כשיישומון ירוץ בטלפון או בענן הוא יופיע כאן, בזמן אמת.'}</p>
        </div>
      ) : (
        groups.map(([d, items]) => (
          <div key={d}>
            <div class="hday">{d}</div>
            <div class="hlist">
              {items.map((h) => <HistoryItem key={h.id} h={h} fresh={fresh.has(h.id)} />)}
            </div>
          </div>
        ))
      )}
    </div>
  );
}

const DEVICE: Record<string, [string, string]> = { android: ['טלפון', 'phone'], cloud: ['ענן', 'cloudclock'], web: ['דפדפן', 'globe'], desktop: ['מחשב', 'device_link'] };

function HistoryItem({ h, fresh }: { h: HistoryEntry; fresh: boolean }) {
  const c = h.trigger ? triggerCat(h.trigger) : cat('');
  const dev = DEVICE[h.device] || [h.device, 'zap'];
  const tl = h.triggerLabel || triggerDef(h.trigger)?.label || '';
  return (
    <div class={'card hitem' + (fresh ? ' fresh' : '')}>
      <span class="tile sm" style={{ '--c': h.ok ? c.color : 'var(--err)' } as any}><Icon name={h.ok ? c.icon : 'alert'} size={18} /></span>
      <div class="body">
        <div class="t1">
          <span>{h.ruleName || 'ללא שם'}</span>
          {h.test && <span class="badge">בדיקה</span>}
          <span class="time">{clock(h.ts)}</span>
        </div>
        <div class="t2">
          {h.fire ? 'הענן הפעיל ושלח לטלפון' : <>{tl}{h.actions.length ? ` ← ${h.actions.join(', ')}` : ''}</>}
        </div>
        <div class="t2" style={{ display: 'flex', gap: '6px', alignItems: 'center' }}>
          <span class="badge"><Icon name={dev[1]} size={13} />{dev[0]}</span>
          <span class={'badge ' + (h.ok ? 'ok' : 'err')}><Icon name={h.ok ? 'check' : 'x'} size={13} />{h.ok ? 'הצליח' : 'נכשל'}</span>
        </div>
        {h.error && <div class="errtxt">{h.error}</div>}
      </div>
    </div>
  );
}

/* ================= templates ================= */
function TemplatesView({ env, onAdd, onEdit }: { env: RulesEnvelope; onAdd: (r: Rule) => void; onEdit: (r: Rule) => void }) {
  const names = new Set(env.rules.map((r) => r.name));
  const make = (t: typeof cloudTemplates[number]): Rule => {
    const now = Date.now();
    return { id: uuid(), name: t.rule.name, enabled: true, trigger: JSON.parse(JSON.stringify(t.rule.trigger)), conditions: { ...t.rule.conditions },
      actions: JSON.parse(JSON.stringify(t.rule.actions)), createdAt: now, updatedAt: now, lastRunAt: null, runCount: 0 };
  };
  return (
    <div>
      <div class="card hero">
        <span class="tile" style={{ '--c': 'var(--accent)', width: '64px', height: '64px', borderRadius: '20px' } as any}><Icon name="sparkle" size={32} /></span>
        <div style={{ flex: 1 }}>
          <h1>תבניות מוכנות</h1>
          <p>לחיצה אחת והיישומון רץ בענן. אפשר לערוך לפני ההפעלה. תבניות של הטלפון נמצאות באפליקציה.</p>
        </div>
      </div>
      <div class="section-h"><h2>רצות בענן</h2><span class="sub">{cloudTemplates.length}</span></div>
      <div class="grid three">
        {cloudTemplates.map((t, i) => {
          const c = triggerCat(t.rule.trigger.type);
          const added = names.has(t.rule.name);
          return (
            <div class={'card tpl' + (added ? ' added' : '')} style={{ animationDelay: i * 35 + 'ms' }} key={t.id}>
              <span class="tile" style={{ '--c': c.color } as any}><Icon name={c.icon} size={24} /></span>
              <div class="txt"><h3>{t.name}</h3><p>{t.desc}</p></div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: '6px' }}>
                {added ? <span class="btn small added"><Icon name="check" size={16} />פעיל</span> : <button class="btn small primary" onClick={() => onAdd(make(t))}>הפעל</button>}
                {!added && <button class="btn small soft" onClick={() => onEdit(make(t))}>ערוך</button>}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
}

/* ================= settings ================= */
function SettingsView({ pair, theme, toggleTheme, onRefresh, onUnpair, toast }: { pair: Ctx; theme: Theme; toggleTheme: () => void; onRefresh: () => void; onUnpair: () => void; toast: (t: string, k?: Toast['kind']) => void }) {
  const [notif, setNotif] = useState<string>(() => ('Notification' in window ? Notification.permission : 'unsupported'));
  const mask = (s: string) => (s.length > 10 ? s.slice(0, 6) + '…' + s.slice(-3) : s);
  const askNotif = async () => { try { setNotif(await Notification.requestPermission()); } catch { /* */ } };
  return (
    <div>
      <div class="section-h" style={{ marginTop: '4px' }}><h2>הגדרות</h2></div>
      <div class="card set">
        <div class="setrow">
          <span class="ic"><Icon name={theme === 'dark' ? 'moon' : 'sun'} size={20} /></span>
          <span class="tx"><b>מצב כהה</b><span>{theme === 'dark' ? 'פעיל' : 'כבוי'}</span></span>
          <button class={'toggle' + (theme === 'dark' ? ' on' : '')} role="switch" aria-checked={theme === 'dark'} onClick={toggleTheme} />
        </div>
        <div class="setrow">
          <span class="ic"><Icon name="bell" size={20} /></span>
          <span class="tx"><b>התראות בדפדפן</b><span>פושים רגילים (לא מוצפנים) יוצגו כהתראה{notif === 'denied' ? ' — חסום בהגדרות הדפדפן' : ''}</span></span>
          {notif === 'granted' ? <span class="badge ok"><Icon name="check" size={13} />מופעל</span>
            : notif === 'default' ? <button class="btn small soft" onClick={askNotif}>אפשר</button>
            : <span class="badge">{notif === 'denied' ? 'חסום' : 'לא נתמך'}</span>}
        </div>
        <div class="setrow">
          <span class="ic"><Icon name="refresh" size={20} /></span>
          <span class="tx"><b>טען מחדש מהענן</b><span>יישומונים, כפתורים והיסטוריה</span></span>
          <button class="btn small soft" onClick={() => { onRefresh(); toast('טוען…', 'info'); }}>רענן</button>
        </div>
      </div>

      <div class="section-h"><h2>חיבור</h2></div>
      <div class="card set">
        <div class="setrow">
          <span class="ic"><Icon name="shield" size={20} /></span>
          <span class="tx"><b>מחובר לטלפון</b><span>הצפנה וחתימה מקצה לקצה · ערוצים <span class="mono">{mask(pair.pair.r)}</span> , <span class="mono">{mask(pair.pair.e)}</span></span></span>
        </div>
        <div class="setrow">
          <span class="ic"><Icon name="device_link" size={20} /></span>
          <span class="tx"><b>{pair.pair.n}</b><span>מזהה המחשב הזה <span class="mono" dir="ltr">{pair.webKid}</span> · טלפון <span class="mono" dir="ltr">{pair.deviceKid}</span></span></span>
        </div>
        <div class="setrow">
          <span class="ic"><Icon name="info" size={20} /></span>
          <span class="tx"><b>היישומונים לא מתעדכנים?</b><span>אם הקוד בוטל בטלפון, הדבק קוד חדש</span></span>
        </div>
        <div class="setrow">
          <span class="ic" style={{ color: 'var(--err)' }}><Icon name="power" size={20} /></span>
          <span class="tx"><b>נתק מכשיר</b><span>מוחק את קוד החיבור מהדפדפן הזה</span></span>
          <button class="btn small danger" onClick={onUnpair}>נתק</button>
        </div>
      </div>

      <div class="section-h"><h2>אודות</h2></div>
      <div class="card set">
        <div class="setrow">
          <span class="ic"><Logo size={28} /></span>
          <span class="tx"><b>ifbbb {VERSION}</b><span>{isTauri() ? 'אפליקציית מחשב · מתעדכנת לבד' : 'אפליקציית רשת'}</span></span>
        </div>
        {!isTauri() && (
          <a class="setrow" href="https://israelb014.github.io/ifbbb/" target="_blank" rel="noopener" style={{ textDecoration: 'none', color: 'inherit' }}>
            <span class="ic"><Icon name="download" size={20} /></span>
            <span class="tx"><b>הורדות</b><span>אנדרואיד, Windows, Linux</span></span>
            <Icon name="chevron" size={18} class="muted" />
          </a>
        )}
      </div>
    </div>
  );
}
