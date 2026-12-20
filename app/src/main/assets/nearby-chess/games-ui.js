(() => {
  'use strict';
  const q = s => document.querySelector(s), board=q('#board'), controls=q('#controls'), status=q('#status'), notice=q('#notice'), restart=q('#new');
  const titles={draughts:'English draughts',connect4:'Connect 4',schotten:'Schotten Totten'};
  const rules={draughts:'White moves first. Capture whenever possible, and finish any chain with the same piece. Men move and capture forward; kings can go both ways. Crowning ends your turn. Win by leaving your opponent with no legal move.',connect4:'Red goes first. Tap any square in a column to drop a disc. Four in a row, column, or diagonal wins.',schotten:'Play one card at a stone. If no claims remain, the game draws a card and ends your turn automatically. Win three neighboring stones or any five. Formations, strongest first: color run, three of a kind, one color, run, sum. Ties go to higher total, then first to finish. An unfinished stone is claimable only if no unseen cards could beat you.'};
  let stoneArt = null;
  const clans=['Red','Orange','Gold','Green','Blue','Purple'];
  let game, selected=null, offline=false, busy=false, ticket=0, hiddenTurn=false;
  const el=(tag,klass,text)=>{const e=document.createElement(tag);if(klass)e.className=klass;if(text!==undefined)e.textContent=text;return e;};
  const btn=(txt,event,klass)=>{const b=el('button',klass,txt);b.type='button';b.onclick=event;return b;};
  function player(side){return game.kind==='connect4'?(side==='w'?'Red':'Yellow'):(side==='w'?'White':'Black');}
  function grids(){
    const draughts=game.kind==='draughts', len=draughts?64:42, cols=draughts?8:7;
    const order=Array.from({length:len},(_,i)=>i);
    if(draughts&&game.side==='b')order.reverse();
    board.className='grid '+game.kind;
    board.setAttribute('aria-label',titles[game.kind]+' board');
    if(draughts&&game.chain>=0) selected=game.chain;
    board.replaceChildren(...order.map(i=>{
      const r=Math.floor(i/cols), c=i%cols, p=game.cells[i], action=draughts?selected+'-'+i:''+c;
      const b=btn('',()=>{
        if(offline||busy)return;
        if(game.legal.includes(action)) send('move',action);
        else if(draughts){selected=game.legal.some(a=>a.startsWith(i+'-'))?i:null;render();}
      },'square');
      if((r+c)%2)b.classList.add('dark');
      if(i===selected)b.classList.add('selected');
      if(draughts&&game.legal.includes(action)&&!offline)b.classList.add('target');
      if(draughts?game.last?.includes(i):game.last===i)b.classList.add('last');
      if(draughts){
        const location='abcdefgh'[c]+(8-r), king=p&&p!==p.toLowerCase();
        b.setAttribute('aria-label',location+(p?' '+player(p.toLowerCase())+(king?' king':' man'):''));
        if(p)b.append(el('span','disc '+p.toLowerCase(),king?'♛':''));
      } else {
        b.setAttribute('aria-label','Column '+(c+1)+', row '+(r+1)+(p?', '+player(p):', empty'));
        b.append(el('span','disc '+(p==='w'?'red':p==='b'?'yellow':'empty')));
      }
      return b;
    }));
  }
  function card(id,interactive=false){
    if(id===undefined)return el('span','card hole');
    const c=Math.floor(id/9), n=1+id%9;
    const piece=interactive?btn(clans[c][0]+n,()=>{selected=selected===id?null:id;render();},'card c'+c):el('span','card c'+c,clans[c][0]+n);
    piece.setAttribute('aria-label',clans[c]+' '+n);
    if(interactive&&selected===id)piece.classList.add('selected');
    return piece;
  }
  function stones(){
    const own=game.side==='both'?game.turn:game.side, enemy=own==='w'?'b':'w';
    board.className='stones'; board.setAttribute('aria-label','Nine numbered stones');
    if (stoneArt === null) {
      stoneArt = 'loading';
      const probe = new Image();
      probe.onload = () => { stoneArt = 'photo'; render(); };
      probe.onerror = () => { stoneArt = 'plain'; };
      probe.src = 'stones.png';
    }
    board.replaceChildren(...game.stones.map((s,i)=>{
      const stone=el('div','stone'+(s.owner===own?' own':s.owner?' enemy':''));
      const row=(side)=>{const a=el('div','row'); a.setAttribute('aria-label',player(side)+' cards');for(let j=0;j<3;j++)a.append(card(s[side][j]));return a;};
      const action=game.phase==='claim'?'claim-'+i:'play-'+selected+'-'+i;
      const legal=!offline&&!hiddenTurn&&game.legal.includes(action);
      const label=s.owner?(i+1)+' · '+player(s.owner):(legal&&game.phase==='claim'?'Claim ':'Stone ')+(i+1);
      const b=btn('',()=>send('move',action),'stone-button tile-'+i+(legal?' available':''));
      if(stoneArt==='photo') b.classList.add('official-tile');
      b.append(el('span','stone-label',s.owner?(i+1)+' · '+player(s.owner):(legal&&game.phase==='claim'?'Claim ':'')+(i+1)));
      b.setAttribute('aria-label', label);
      b.disabled=!legal;
      stone.append(row(enemy),b,row(own)); return stone;
    }));
    controls.append(el('div','caption','Deck: '+game.deckCount+' · '+player(enemy)+' hand: '+game.handCount[enemy]));
    if(hiddenTurn&&!game.result){
      controls.append(btn('Reveal '+player(game.turn)+'’s hand',()=>send('reveal'))); return;
    }
    if(game.hand&&!game.result){
      const hand=el('div','hand');
      game.hand.forEach(id=>{
        const selectable=game.legal.some(a=>a.startsWith('play-'+id+'-'))&&!offline;
        hand.append(card(id,selectable));
      });
      controls.append(el('div','caption','Your hand'),hand);
    }
    if(!offline&&game.legal.includes('done'))controls.append(btn(game.deckCount?'Draw and end turn':'End turn',()=>send('move','done')));
    if(!offline&&game.legal.includes('pass'))controls.append(btn('No playable card · continue',()=>send('move','pass')));
  }
  function render(){
    if(!game)return;
    const schotten=game.kind==='schotten';
    document.body.classList.toggle('schotten',schotten);
    hiddenTurn=schotten&&game.side==='both'&&!game.hand;
    q('#title').textContent=titles[game.kind]; q('#rules').textContent=rules[game.kind];
    const who=game.side==='both'?'':'You’re '+player(game.side)+' · ';
    const task=hiddenTurn?' · pass the phone':schotten&&game.turn!==game.side&&game.side!=='both'?'':schotten?(game.phase==='claim'?' · claim stones or end turn':' · choose a card'):game.chain>=0?' · continue the jump':'';
    status.textContent=offline?'Disconnected · retrying…':game.result||who+player(game.turn)+' to move'+task;
    controls.replaceChildren(); if(schotten)stones();else grids();
    restart.hidden=game.side==='b';restart.disabled=offline;
  }
  async function fetchState(route='state',args){
    const my=++ticket, controller=new AbortController(), timer=setTimeout(()=>controller.abort(),2700);
    try{
      const r=await fetch(route+(args?'?'+new URLSearchParams(args):''),{method:args?'POST':'GET',headers:args?{'X-Nearby-Chess':'1'}:{},cache:'no-store',signal:controller.signal});
      if(!r.ok)throw Error('HTTP '+r.status);
      const next=await r.json(); if(ticket!==my)return;
      const changed=!game||game.rev!==next.rev, reconnect=offline;
      offline=false;
      if(changed||args||reconnect){
        if(!changed&&!args&&game&&game.side==='both'&&game.hand){next.hand=game.hand;next.legal=game.legal;}
        if(changed)selected=null;
        game=next;
        notice.textContent=next.error||'';render();
      }
    }catch(e){if(ticket===my){offline=true;if(game)render();else status.textContent='Can’t reach the board · stay on the host’s Wi-Fi';}}
    finally{clearTimeout(timer);}
  }
  async function send(route,move=''){
    if(busy||offline||!game)return;
    busy=true;
    try{
      const turn=game.turn, open=game.kind==='schotten'&&game.side==='both'&&!!game.hand;
      const rev=game.rev;
      await fetchState(route,{rev,uci:move});
      if(open&&!offline&&!game.result&&turn===game.turn&&route==='move'&&game.rev!==rev&&move!=='done'&&move!=='pass') await fetchState('reveal',{rev:game.rev});
    }finally{busy=false;}
  }
  restart.onclick=()=>{if(game&&(game.result||game.rev===0||confirm('Replace this game?')))send('new');};
  async function poll(){if(!busy)await fetchState();setTimeout(poll,850);}
  poll();
})();