// Local, server-authoritative rules. No network or DOM dependencies.
function makeNearbyRules(kind) {
  var turn, rev = 0, finish, state, last;
  function sides(fn) { return {w:fn('w'), b:fn('b')}; }
  function other(side) { return side === 'w' ? 'b' : 'w'; }
  function color(side) { return side === 'w' ? 'White' : 'Black'; }
  function win() { finish = kind === 'connect4' ? (turn === 'w' ? 'Red wins' : 'Yellow wins') : color(turn)+' wins'; }
  function filled(n, value) { var a=[]; while (n--) a.push(value); return a; }
  function reset() {
    turn = 'w'; last = null; finish = null;
    if (kind === 'connect4') state = {cells:filled(42,'')};
    else if (kind === 'draughts') {
      var cells=filled(64,'');
      for (var j=0;j<64;j++) { var r=j>>3, c=j%8; if ((r+c)%2) cells[j]=r<3?'b':r>=5?'w':''; }
      state={cells:cells, chain:-1, quiet:0, seen:{}};
      state.seen[signature()]=1;
    } else {
      var deck=[], stones=[];
      for (var i=0;i<54;i++) deck.push(i);
      for (var k=53;k>0;k--) { var pick=Math.floor(Math.random()*(k+1)), keep=deck[k]; deck[k]=deck[pick]; deck[pick]=keep; }
      for (var n=0;n<9;n++) stones.push({w:[],b:[],owner:null,first:null});
      state={deck:deck, hands:sides(function(){return deck.splice(0,6);}), stones:stones, phase:'play', passed:0, proofs:null};
    }
  }
  function drops() {
    var out=[]; for(var c=0;c<7;c++) if (!state.cells[c]) out.push(String(c)); return out;
  }
  function drop(action) {
    var c=Number(action), r=5, a=state.cells;
    while(a[7*r+c]) r--;
    a[7*r+c]=turn; last=7*r+c;
    var axes=[[1,0],[0,1],[1,1],[1,-1]];
    for (var i=0;i<axes.length;i++) {
      var n=1, dr=axes[i][0], dc=axes[i][1];
      for (var s=-1;s<=1;s+=2) {
        var y=r+s*dr,x=c+s*dc;
        while(y>=0&&y<6&&x>=0&&x<7&&a[7*y+x]===turn) { n++; y+=s*dr; x+=s*dc; }
      }
      if(n>=4) { win(); return; }
    }
    if (!drops().length) finish='Draw · board full'; else turn=other(turn);
  }
  function signature() { return turn+state.cells.map(function(c){return c||'.';}).join(''); }
  function steps(j,jumps) {
    var cells=state.cells, r=j>>3,c=j%8,p=cells[j], out=[];
    if (!p||p.toLowerCase()!==turn) return out;
    for (var dr=-1;dr<=1;dr+=2) for(var dc=-1;dc<=1;dc+=2) {
      if (p===turn && dr!==(turn==='w'?-1:1)) continue;
      var rr=r+dr*(jumps?2:1), cc=c+dc*(jumps?2:1), mid=cells[(r+dr)*8+c+dc];
      if(rr<0||rr>7||cc<0||cc>7||cells[rr*8+cc]) continue;
      if(!jumps || mid && mid.toLowerCase()!==turn) out.push(j+'-'+(rr*8+cc));
    }
    return out;
  }
  function draughtsMoves() {
    if(state.chain>=0) return steps(state.chain,true);
    var captures=[], normal=[];
    for(var j=0;j<64;j++) { captures=captures.concat(steps(j,true)); normal=normal.concat(steps(j,false)); }
    return captures.length ? captures : normal;
  }
  function advance(action) {
    var parts=action.split('-'), a=Number(parts[0]), b=Number(parts[1]), cells=state.cells;
    var capture=Math.abs((a>>3)-(b>>3))===2, man=cells[a]===turn;
    var crown=man&&((b>>3)===(turn==='w'?0:7));
    cells[b]=crown?turn.toUpperCase():cells[a]; cells[a]='';
    if(capture) cells[(a+b)/2]='';
    last=[a,b];
    if(capture&&!crown&&steps(b,true).length) { state.chain=b; return; }
    state.quiet=capture||man?0:state.quiet+1;
    state.chain=-1;
    turn=other(turn);
    if(!draughtsMoves().length) { turn=other(turn); win(); return; }
    var key=signature(); state.seen[key]=(state.seen[key]||0)+1;
    if(state.seen[key]>=3) finish='Draw · repeated position';
    else if(state.quiet>=80) finish='Draw · 40 moves per side without a capture or man move';
  }
  function rank(card) { return card%9+1; }
  function formation(a,b,c) {
    var x=rank(a),y=rank(b),z=rank(c), sum=x+y+z;
    var flush=(a/9|0)===(b/9|0)&&(a/9|0)===(c/9|0);
    var run=Math.max(x,y,z)-Math.min(x,y,z)===2&&x!==y&&x!==z&&y!==z;
    return 32*(run&&flush?4:x===y&&y===z?3:flush?2:run?1:0)+sum;
  }
  function score(cards) { return formation(cards[0],cards[1],cards[2]); }
  function proof(stone,pool) {
    var own=stone[turn], enemy=stone[other(turn)];
    if(stone.owner||own.length!==3) return false;
    var target=score(own);
    if(enemy.length===3) {
      var opponent=score(enemy);
      return target>opponent || target===opponent&&stone.first===turn;
    }
    // Treat even the claimant's hand as unknown. Only public cards rule out completions.
    for(var i=0;i<pool.length;i++) {
      if(enemy.length===2) { if(formation(enemy[0],enemy[1],pool[i])>target) return false; continue; }
      for(var j=i+1;j<pool.length;j++) {
        if(enemy.length===1) { if(formation(enemy[0],pool[i],pool[j])>target) return false; continue; }
        for(var k=j+1;k<pool.length;k++) if(formation(pool[i],pool[j],pool[k])>target) return false;
      }
    }
    return true;
  }
  function cardMoves() {
    var moves=[], stones=state.stones;
    if(state.phase==='claim') {
      if (!state.proofs) {
        var seen=filled(54,false), pool=[];
        stones.forEach(function(s){ s.w.concat(s.b).forEach(function(c){seen[c]=true;}); });
        for(var card=0;card<54;card++) if(!seen[card]) pool.push(card);
        state.proofs=[];
        stones.forEach(function(s,i){if(proof(s,pool)) state.proofs.push('claim-'+i);});
      }
      return state.proofs.concat('done');
    }
    state.hands[turn].forEach(function(c) { stones.forEach(function(s,i) {
      if(!s.owner&&s[turn].length<3) moves.push('play-'+c+'-'+i);
    }); });
    return moves.length?moves:['pass'];
  }
  function endCardTurn(draw) {
    if(draw&&state.deck.length) state.hands[turn].push(state.deck.pop());
    state.phase='play'; state.proofs=null; turn=other(turn);
  }
  function endIfNoClaims() {
    if(cardMoves().length===1) endCardTurn(true);
  }
  function cardAction(action) {
    var parts=action.split('-'), op=parts[0];
    if(op==='play') {
      var id=Number(parts[1]), i=Number(parts[2]), s=state.stones[i], h=state.hands[turn];
      h.splice(h.indexOf(id),1); s[turn].push(id); if(s[turn].length===3&&!s.first) s.first=turn;
      state.phase='claim'; state.passed=0; state.proofs=null; last=i;
      endIfNoClaims();
    } else if(op==='claim') {
      var index=Number(parts[1]); state.stones[index].owner=turn; last=index; state.proofs=null;
      var count=0, consecutive=0;
      for(var j=0;j<9;j++) {
        if(state.stones[j].owner===turn) { count++; consecutive++; } else consecutive=0;
        if(count===5||consecutive===3) { win(); return; }
      }
      endIfNoClaims();
    } else {
      if(op==='pass') {
        // If the board is filled, allow unresolved winning formations to be claimed without a card.
        state.phase='claim'; state.proofs=null;
        if(cardMoves().length>1) { state.passed=0; return; }
        if(++state.passed===2) { finish='Draw · no playable cards or claimable stones'; return; }
      }
      endCardTurn(op==='done');
    }
  }
  function allowed() { return kind==='connect4'?drops():kind==='draughts'?draughtsMoves():cardMoves(); }
  reset();
  return function (side, op, expected, action) {
    var error=null, both=side==='both';
    if(op==='new'||op==='move'||op==='reveal') {
      if(rev!==expected) error='Board changed. Try again.';
      else if(op==='new') { reset(); rev++; }
      else if(op==='move') {
        if(finish) error='Game over.';
        else if(!both&&side!==turn) error='Not your turn.';
        else if(allowed().indexOf(action)===-1) error='Illegal move.';
        else { if(kind==='connect4') drop(action); else if(kind==='draughts') advance(action); else cardAction(action); rev++; }
      }
    }
    var hidden=kind==='schotten', canSee=!hidden||!both||(op==='reveal'&&!error);
    var data={kind:kind,side:side,rev:rev,turn:turn,last:last,result:finish,error:error,
      legal:!finish&&canSee&&(both||turn===side)?allowed():[]};
    if(hidden) {
      data.phase=state.phase; data.stones=state.stones; data.deckCount=state.deck.length;
      data.handCount=sides(function(color){return state.hands[color].length;});
      if(canSee) data.hand=state.hands[both?turn:side].slice().sort(function(a,b){return a-b;});
    } else { data.cells=state.cells; if(kind==='draughts') data.chain=state.chain; }
    return JSON.stringify(data);
  };
}
