(() => {
  'use strict';
  const board = document.querySelector('#board'), status = document.querySelector('#status');
  const notice = document.querySelector('#notice'), promotion = document.querySelector('#promotion');
  const flip = document.querySelector('#flip'), restart = document.querySelector('#new');
  const letters = 'abcdefgh', pieces = {K:'♔',Q:'♕',R:'♖',B:'♗',N:'♘',P:'♙',k:'♚',q:'♛',r:'♜',b:'♝',n:'♞',p:'♟'};
  const names = {p:'pawn',q:'queen',r:'rook',b:'bishop',n:'knight',k:'king'};
  let state = null, selection = null, flipped = false, busy = false, offline = false, pending = '', seq = 0;
  const label = color => color === 'w' ? 'White' : 'Black';
  function render() {
    if (!state) return;
    const map = {}, ordering = [];
    state.fen.split(' ')[0].split('/').forEach((row, r) => {
      let f = 0;
      Array.from(row).forEach(c => { if (/\d/.test(c)) f += Number(c); else map[letters[f++]+(8-r)] = c; });
    });
    for (let r = 8; r > 0; --r) for (const f of letters) ordering.push(f+r);
    if (flipped) ordering.reverse();
    const legal = offline ? [] : state.legal;
    const focus = document.activeElement?.dataset?.square;
    board.replaceChildren(...ordering.map((s, i) => {
      const button = document.createElement('button'), piece = map[s], original = letters.indexOf(s[0])+Number(s[1]);
      button.className = 'square '+(original % 2 ? 'dark' : 'light');
      if (state.last && [state.last.slice(0,2),state.last.slice(2,4)].includes(s)) button.classList.add('last');
      if (selection === s) button.classList.add('selected');
      if (selection && legal.some(m => m.startsWith(selection+s))) button.classList.add('legal');
      button.type = 'button'; button.dataset.square = s;
      button.setAttribute('aria-label', s+(piece ? ' '+label(piece===piece.toUpperCase()?'w':'b')+' '+names[piece.toLowerCase()] : ''));
      button.textContent = piece ? pieces[piece]+'\uFE0E' : '';
      if (i%8===0 || i>=56) { const caption=document.createElement('span'); caption.className='coord'; caption.textContent=(i%8===0?s[1]:'')+(i>=56?s[0]:''); button.append(caption); }
      button.onclick = () => choose(s);
      return button;
    }));
    if (focus) board.querySelector(`[data-square="${focus}"]`)?.focus();
    const who = state.side === 'both' ? '' : 'You’re '+label(state.side)+' · ';
    status.textContent = offline ? 'Disconnected · retrying…' : who+(state.result || label(state.turn)+' to move'+(state.check?' · check':''));
    restart.hidden = state.side === 'b';
  }
  function choose(square) {
    if (!state || busy || offline) return;
    const opts = selection ? state.legal.filter(m => m.startsWith(selection+square)) : [];
    if (opts.length > 1) {
      pending = selection+square;
      promotion.replaceChildren(...opts.map(m => { const b=document.createElement('button'); b.textContent=names[m[4]]; b.onclick=()=>{if(pending) send('move',m);}; return b; }));
      promotion.hidden=false;
    } else if (opts.length === 1) send('move',opts[0]);
    else {
      pending=''; promotion.hidden=true;
      selection = square !== selection && state.legal.some(m => m.startsWith(square)) ? square : null;
      render();
    }
  }
  async function update(path, options) {
    const ticket=++seq, controller=new AbortController();
    const timeout=setTimeout(()=>controller.abort(),2700);
    try {
      const r=await fetch(path, {...options, cache:'no-store', signal:controller.signal});
      if(!r.ok) throw Error('HTTP '+r.status);
      const next=await r.json();
      if (ticket!==seq) return;
      const reconnect=offline;
      offline=false;
      if (!state) flipped = next.side==='b';
      const changed = !state || state.rev!==next.rev;
      if(changed || options?.method === 'POST') { selection=null; pending=''; promotion.hidden=true; notice.textContent=next.error||''; }
      state=next;
      if(changed || reconnect || options?.method==='POST') render();
    } catch (e) {
      if (ticket!==seq) return;
      offline=true;
      if(state) render(); else status.textContent='Can’t reach the board · stay on the host’s Wi-Fi';
    } finally { clearTimeout(timeout); }
  }
  async function send(route, move='') {
    if (busy || offline || !state) return;
    busy=true; pending=''; promotion.hidden=true;
    try { await update(route+'?'+new URLSearchParams({rev:state.rev,uci:move}), {method:'POST', headers:{'X-Nearby-Chess':'1'}}); }
    finally { busy=false; }
  }
  flip.onclick=()=>{flipped=!flipped; render();};
  restart.onclick=()=>{if (state && (state.result || state.rev===0 || confirm('Replace the current game?'))) send('new');};
  async function poll(){ if(!busy) await update('state'); setTimeout(poll,850); }
  poll();
})();