import { useEffect, useState } from 'preact/hooks';
import { Icon } from './icons';
import { isTauri } from './util';

/** Tauri-only: checks GitHub latest.json on launch and offers install + relaunch. */
export function UpdateBanner() {
  const [upd, setUpd] = useState<any>(null);
  const [state, setState] = useState<'idle' | 'busy' | 'err'>('idle');
  const [pct, setPct] = useState(0);

  useEffect(() => {
    if (!isTauri()) return;
    let cancelled = false;
    (async () => {
      try {
        const { check } = await import('@tauri-apps/plugin-updater');
        const u = await check();
        if (!cancelled && u) setUpd(u);
      } catch (e) {
        console.warn('update check failed', e);
      }
    })();
    return () => { cancelled = true; };
  }, []);

  if (!upd) return null;

  const install = async () => {
    setState('busy');
    try {
      let total = 0, got = 0;
      await upd.downloadAndInstall((ev: any) => {
        if (ev.event === 'Started') total = ev.data?.contentLength || 0;
        else if (ev.event === 'Progress') { got += ev.data?.chunkLength || 0; if (total) setPct(Math.round((got / total) * 100)); }
      });
      const { relaunch } = await import('@tauri-apps/plugin-process');
      await relaunch();
    } catch (e) {
      console.error(e);
      setState('err');
    }
  };

  return (
    <div class="banner" role="status">
      <Icon name="download" size={24} />
      <div class="tx">
        גרסה חדשה זמינה{upd.version ? ` — ${upd.version}` : ''}
        <small>{state === 'busy' ? `מוריד ומתקין… ${pct ? pct + '%' : ''}` : state === 'err' ? 'העדכון נכשל — נסה שוב' : 'העדכון ייקח רגע, והאפליקציה תיפתח מחדש'}</small>
      </div>
      <button class="btn" disabled={state === 'busy'} onClick={install}>
        {state === 'busy' ? <Icon name="refresh" class="spin" size={18} /> : <Icon name="refresh" size={18} />}
        עדכן והפעל מחדש
      </button>
    </div>
  );
}
