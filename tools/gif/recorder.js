// Runs inside the LagLess dev page. Defines window.__record(run, label, settings).
(() => {
  const L = window.lagless;
  L.conn.sim.set({ latencyMs: 150, jitterMs: 10, lossPct: 0 });
  const W = 420, H = 280, BAR = 30;
  const out = document.createElement('canvas'); out.width = W; out.height = H + BAR;
  const g = out.getContext('2d');
  const ARROW = { KeyW: '\u2191', KeyS: '\u2193', KeyA: '\u2190', KeyD: '\u2192' };
  const held = new Set();
  const key = (type, code) => { window.dispatchEvent(new KeyboardEvent(type, { code, bubbles: true })); type === 'keydown' ? held.add(code) : held.delete(code); };
  const script = [[0,'keydown','KeyD'],[1100,'keyup','KeyD'],[1100,'keydown','KeyS'],[1800,'keyup','KeyS'],[1800,'keydown','KeyA'],[2900,'keyup','KeyA'],[3500,'keydown','KeyW'],[4200,'keyup','KeyW'],[4200,'keydown','KeyD'],[5200,'keyup','KeyD']];
  // Un-recorded pre-roll: walk (with prediction on) to the same start point every run.
  const steer = (tx, ty) => new Promise(ok => {
    Object.assign(L.settings, { prediction: true, reconciliation: true, interpolation: true });
    const iv = setInterval(() => {
      const me = L.players.find(p => p.id === L.myId);
      if (!me) return;
      const want = new Set();
      if (me.x < tx - 20) want.add('KeyD'); if (me.x > tx + 20) want.add('KeyA');
      if (me.y < ty - 20) want.add('KeyS'); if (me.y > ty + 20) want.add('KeyW');
      for (const c of [...held]) if (!want.has(c)) key('keyup', c);
      for (const c of want) if (!held.has(c)) key('keydown', c);
      if (want.size === 0) { clearInterval(iv); ok(); }
    }, 50);
  });
  window.__record = (run, label, s) => new Promise(async done => {
    await steer(520, 420);
    Object.assign(L.settings, s);
    setTimeout(() => {
      const t0 = performance.now(); let i = 0; const posts = []; let si = 0;
      const iv = setInterval(() => {
        const t = performance.now() - t0;
        while (si < script.length && script[si][0] <= t) { key(script[si][1], script[si][2]); si++; }
        g.fillStyle = '#0f1117'; g.fillRect(0, 0, W, H + BAR);
        // Crop to the world region where both players move: x 500-1200, y 333-800 (3:2).
        const k = L.renderer.canvas.width / 1200;
        g.drawImage(L.renderer.canvas, 500 * k, 333 * k, 700 * k, 467 * k, 0, BAR, W, H);
        g.fillStyle = '#e6e6e6'; g.font = 'bold 15px sans-serif'; g.textBaseline = 'middle';
        g.fillText(label, 10, BAR / 2);
        g.font = 'bold 16px sans-serif'; g.fillStyle = '#ffd166';
        g.fillText('keys ' + ([...held].map(c => ARROW[c]).join(' ') || '\u00b7'), W - 80, BAR / 2);
        const idx = i++;
        posts.push(new Promise(res => out.toBlob(b => fetch(`http://127.0.0.1:5199/?run=${run}&i=${idx}`, { method: 'POST', body: b }).then(r => { if (!r.ok) window.__postErrors = (window.__postErrors||0)+1; res(); }, () => { window.__postErrors = (window.__postErrors||0)+1; res(); }), 'image/png')));
        if (t >= 6000) { clearInterval(iv); for (const c of [...held]) key('keyup', c); Promise.all(posts).then(() => done({ run, frames: i, ms: Math.round(performance.now() - t0), postErrors: window.__postErrors||0 })); }
      }, 50);
    }, 3000);
  });
})();
