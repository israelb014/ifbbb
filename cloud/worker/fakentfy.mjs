// Minimal in-process ntfy server for offline tests (POST /<topic>, GET /<topic>/json?poll=1&since=all|<unix>|<id>).
import http from 'node:http';

export async function startFakeNtfy() {
  const topics = new Map();
  let seq = 0;
  const srv = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://local');
    const parts = u.pathname.split('/').filter(Boolean).map(decodeURIComponent);
    if (req.method === 'POST' && parts.length === 1) {
      const chunks = [];
      req.on('data', (c) => chunks.push(c));
      req.on('end', () => {
        const topic = parts[0];
        const ev = {
          id: 'f' + String(++seq).padStart(8, '0'), time: Math.floor(Date.now() / 1000), event: 'message', topic,
          message: Buffer.concat(chunks).toString('utf8'),
        };
        for (const k of ['title', 'click', 'attach']) if (u.searchParams.get(k)) ev[k] = u.searchParams.get(k);
        if (u.searchParams.get('tags')) ev.tags = u.searchParams.get('tags').split(',');
        if (!topics.has(topic)) topics.set(topic, []);
        topics.get(topic).push(ev);
        res.setHeader('content-type', 'application/json');
        res.end(JSON.stringify(ev));
      });
      return;
    }
    if (req.method === 'GET' && parts.length === 2 && parts[1] === 'json') {
      const list = topics.get(parts[0]) || [];
      const since = u.searchParams.get('since') || 'all';
      let out = list;
      if (/^\d+$/.test(since)) out = list.filter((e) => e.time >= Number(since));
      else if (since !== 'all') {
        const i = list.findIndex((e) => e.id === since);
        out = i >= 0 ? list.slice(i + 1) : list;
      }
      res.setHeader('content-type', 'application/x-ndjson');
      res.end(out.map((e) => JSON.stringify(e)).join('\n') + (out.length ? '\n' : ''));
      return;
    }
    res.statusCode = 404;
    res.end('{}');
  });
  await new Promise((r) => srv.listen(0, '127.0.0.1', r));
  const base = `http://127.0.0.1:${srv.address().port}`;
  return { base, topics, close: () => new Promise((r) => srv.close(r)) };
}
