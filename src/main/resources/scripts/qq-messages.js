((bridge, installImagePreview) => {
  const make = (tag, cls, text, parent) => {
    const node = document.createElement(tag); if (cls) node.className = cls;
    if (text) node.textContent = text; if (tag === 'button') node.type = 'button'; parent?.append(node); return node;
  };
  const host = make('div', '', '', document.body), shadow = host.attachShadow({mode: 'open'});
  host.id = 'happyu-qq'; host.setAttribute('aria-label', 'Agent QQ 消息');
  make('style', '', `
    :host { display:block; position:fixed; inset:0; background:var(--reader-bg,#202124); color:var(--reader-fg,#d4d4d4);
      font:13px/1.8 -apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif; }
    * { box-sizing:border-box; } [hidden] { display:none !important; }
    ::-webkit-scrollbar { width:8px; height:8px; background:var(--reader-bg); }
    ::-webkit-scrollbar-track,::-webkit-scrollbar-corner { background:var(--reader-bg); }
    ::-webkit-scrollbar-thumb { background:var(--reader-muted); border:2px solid var(--reader-bg); border-radius:8px; }
    ::-webkit-scrollbar-button { display:none; }
    button,select,input { font:inherit; color:var(--reader-fg); background:var(--reader-bg); border:1px solid var(--reader-border);
      border-radius:6px; padding:4px 9px; } button { cursor:pointer; } button:hover { background:var(--reader-card); }
    button:disabled { opacity:.55; cursor:default; } button:focus-visible,a:focus-visible { outline:2px solid var(--reader-link); }
    .shell { height:100%; display:flex; flex-direction:column; }
    .toolbar { display:flex; flex:none; flex-wrap:wrap; align-items:center; gap:7px; padding:10px 14px; border-bottom:1px solid var(--reader-border); }
    .toolbar strong { font-size:12px; white-space:nowrap; } select { flex:1; min-width:120px; max-width:100%; }
    .connection { flex:none; color:var(--reader-muted); font-size:11px; padding:3px 14px; overflow-wrap:anywhere; }
    .panel { flex:none; max-height:42%; overflow:auto; padding:12px; border-bottom:1px solid var(--reader-border); }
    .panel input { width:100%; margin-bottom:8px; } .conversations { display:flex; flex-direction:column; gap:5px; }
    .conversations button { text-align:left; overflow-wrap:anywhere; } [aria-current=true] { color:var(--reader-link); border-color:var(--reader-link); }
    .area { position:relative; flex:1; display:flex; min-height:0; } .viewport { flex:1; min-height:0; min-width:0; overflow:auto;
      overflow-anchor:none; overscroll-behavior:contain; } .thread { width:100%; max-width:860px; margin:auto; padding:18px 18px 84px; }
    .heading,.empty { color:var(--reader-muted); font-size:12px; margin-bottom:18px; } .history { display:block; margin:0 auto 20px; color:var(--reader-muted); font-size:12px; }
    .message { display:grid; grid-template-columns:25px minmax(0,1fr); gap:10px; margin:0 0 18px; overflow-wrap:anywhere; }
    .avatar { border:1px solid var(--reader-border); border-radius:7px; color:var(--reader-link); height:25px; line-height:23px; text-align:center; }
    .meta { display:flex; gap:10px; align-items:baseline; color:var(--reader-muted); font-size:11px; margin-bottom:5px; }
    .author { color:var(--reader-link); font-size:12px; } .time { margin-left:auto; white-space:nowrap; }
    .body { white-space:pre-wrap; } a { color:var(--reader-link); } .self { margin-left:30px; }
    .self .bubble { padding:10px 12px; border:1px solid var(--reader-border); background:var(--reader-card); border-radius:10px 10px 3px 10px; }
    .quote { display:block; width:100%; text-align:left; white-space:pre-wrap; margin-bottom:9px; padding:6px 10px;
      border:0; border-left:2px solid var(--reader-link); border-radius:3px; color:var(--reader-muted); background:var(--reader-card); }
    .image-card,.message-retry { display:block; width:100%; margin:8px 0; text-align:left; color:var(--reader-link); background:var(--reader-card); }
    .latest { position:absolute; right:18px; bottom:12px; max-width:calc(100% - 36px); font-size:12px; box-shadow:0 2px 8px #0003; }
    .footer { flex:none; max-height:25%; overflow:auto; padding:8px 14px; border-top:1px solid var(--reader-border); color:var(--reader-muted); font-size:12px; }
    .footer:empty { display:none; } .divider { grid-column:1/-1; margin:8px 0 12px; color:var(--reader-link); font-size:12px; }
    @media(max-width:420px) { .toolbar strong { width:100%; } .self { margin-left:12px; } }
  `, shadow);
  const shell = make('div', 'shell', '', shadow), toolbar = make('div', 'toolbar', '', shell);
  make('strong', '', 'Agent · QQ', toolbar);
  const select = make('select', '', '', toolbar); select.setAttribute('aria-label', '切换 QQ 会话');
  const showConversations = make('button', '', '会话', toolbar), refresh = make('button', '', '刷新消息', toolbar);
  const reconnect = make('button', '', '重连', toolbar), settings = make('button', '', '设置', toolbar);
  const connection = make('div', 'connection', '正在准备 QQ 消息视图…', shell);
  const panel = make('section', 'panel', '', shell); panel.hidden = true;
  const search = make('input', '', '', panel); search.type = 'search'; search.placeholder = '筛选好友或群组'; search.setAttribute('aria-label', '筛选 QQ 会话');
  const reloadContacts = make('button', '', '刷新会话', panel), contacts = make('div', 'conversations', '', panel);
  const area = make('div', 'area', '', shell), viewport = make('div', 'viewport', '', area), thread = make('main', 'thread', '', viewport);
  const heading = make('div', 'heading', 'AGENT · 消息', thread), history = make('button', 'history', '↑ 上滑加载更早消息', thread);
  const empty = make('div', 'empty', '在桥接端登录 QQ，再点击重连。', thread), content = make('article', 'content', '', thread);
  const latest = make('button', 'latest', '回到最新消息', area), status = make('div', 'footer', '', shell); status.setAttribute('role', 'status');
  const state = {host, shadow, viewport, content, disposed:false, model:null, positions:new Map(), cards:new Map(), following:true,
    lastTop:0, acked:new Map(), sequence:-1, needInitial:false, loadRequested:null};
  window.__happyuQq = state;
  const call = request => Promise.resolve().then(() => bridge(request)).catch(() => {
    if (!state.disposed) status.textContent = '操作尚未完成，请重试或重新打开 QQ 消息。';
  });
  const context = model => model ? model.account + '/' + model.selected : '';
  const bottom = () => viewport.scrollHeight - viewport.clientHeight - viewport.scrollTop < 48;
  const anchor = () => {
    const top = viewport.getBoundingClientRect().top;
    const node = [...content.children].find(n => n.getBoundingClientRect().bottom > top + 2);
    return {id:node?.dataset.messageId || '',offset:node ? node.getBoundingClientRect().top - top : 0,
      top:viewport.scrollTop,bottom:state.following && !state.model?.hasLater && bottom()};
  };
  const savePosition = (immediate = false) => {
    const model = state.model;
    if (!model?.account || !model.selected || state.restoring || state.needInitial) return;
    const position = anchor(); state.positions.set(context(model), position);
    while (state.positions.size > 100) state.positions.delete(state.positions.keys().next().value);
    clearTimeout(state.saveTimer);
    const request = {action:'position',key:model.selected,account:model.account,position};
    if (immediate) call(request); else state.saveTimer = setTimeout(() => call(request), 250);
  };
  const restore = position => {
    const node = position && [...content.children].find(n => n.dataset.messageId === position.id);
    if (!position || position.bottom) viewport.scrollTop = viewport.scrollHeight;
    else if (node) viewport.scrollTop += node.getBoundingClientRect().top - viewport.getBoundingClientRect().top - position.offset;
    else viewport.scrollTop = position.top;
    state.lastTop = viewport.scrollTop;
  };
  const safeUrl = value => {
    try { const url = new URL(value); return ['http:','https:'].includes(url.protocol) && !url.username && !url.password ? url.href : ''; }
    catch (_) { return ''; }
  };
  state.previewBridge = url => bridge({action:'preview',url});
  installImagePreview(state, shadow);
  const appendText = (parent, value) => {
    const text = String(value || ''); let start = 0;
    for (const match of text.matchAll(/https?:\/\/[^\s<>]+/g)) {
      parent.append(document.createTextNode(text.slice(start, match.index)));
      const url = safeUrl(match[0]);
      if (url) { const link = make('a', '', match[0], parent); link.href = url; }
      else parent.append(document.createTextNode(match[0]));
      start = match.index + match[0].length;
    }
    parent.append(document.createTextNode(text.slice(start)));
  };
  const renderMessage = (message, messages, divider) => {
    const target = messages.get(message.replyId);
    const signature = JSON.stringify([message, target?.author, target?.text, divider]);
    const cached = state.cards.get(message.id); if (cached?.signature === signature) return cached.node;
    const card = make('section', 'message' + (message.self ? ' self' : '')); card.dataset.messageId = message.id;
    if (divider) { const line = make('div', 'divider', '以下为本次连接收到的新消息', card); line.setAttribute('role', 'separator'); }
    make('div', 'avatar', message.self ? '›' : '✦', card);
    const bubble = make('div', 'bubble', '', card), meta = make('div', 'meta', '', bubble);
    make('span', 'author', message.author || message.senderId || '未知成员', meta); make('span', '', message.self ? 'YOU' : 'AGENT', meta);
    make('time', 'time', message.time ? new Date(message.time * 1000).toLocaleString() : '', meta);
    if (message.replyId) {
      const quote = make('button', 'quote', target ? '↳ 回复 ' + target.author + '\n' + target.text.slice(0, 240) : '↳ 回复消息 #' + message.replyId, bubble);
      quote.dataset.source = message.id; quote.dataset.target = message.replyId;
      quote.disabled = state.reply?.source === message.id;
    }
    const body = make('div', 'body', '', bubble);
    if (message.recalled) body.textContent = '[消息已撤回]';
    else for (const [index, segment] of (message.segments || []).entries()) {
      if (segment.type === 'image') {
        const button = make('button', 'image-card', '▧ imageView · ' + (segment.name || '图片'), body);
        const url = safeUrl(segment.url); if (url) button.dataset.image = url;
        button.dataset.source = message.id; button.dataset.slot = String(index);
        button.disabled = Boolean(segment.loading) || !url && !segment.file;
        if (segment.loading) button.textContent = '▧ imageView · 正在加载图片…';
        button.title = segment.error || '';
      } else appendText(body, segment.text || '');
    }
    if (!body.childNodes.length && !message.replyId) {
      if (message.incomplete) {
        const retry = make('button', 'message-retry', message.bodyLoading ? '正在加载正文…' : '正文尚未加载 · 点击重试', body);
        retry.dataset.source = message.id; retry.disabled = Boolean(message.bodyLoading);
        if (message.bodyError) { retry.title = message.bodyError; make('div', 'heading', message.bodyError, body); }
      } else body.textContent = message.text || '[非文本消息]';
    }
    state.cards.set(message.id, {node:card,signature}); return card;
  };
  const renderContacts = () => {
    contacts.replaceChildren();
    for (const chat of state.model?.conversations || []) {
      if (!chat.name.toLowerCase().includes(search.value.toLowerCase()) && !chat.key.includes(search.value)) continue;
      const button = make('button', '', (chat.group ? '群 · ' : '') + chat.name + (chat.unread ? ' · ' + chat.unread + (chat.atLeast ? '+' : '') : ''), contacts);
      button.dataset.conversation = chat.key; button.setAttribute('aria-current', String(chat.key === state.model.selected));
    }
  };
  const requestHistory = kind => {
    const model = state.model;
    if (!model?.connected || !model.selected || model.loading || state.loadRequested) return;
    if (kind === 'earlier' && model.exhausted || kind === 'later' && !model.hasLater) return;
    // Commit the visible anchor before the service trims the opposite cache edge.
    savePosition(true);
    state.loadRequested = {context:context(model),revision:model.revision || 0,kind};
    if (kind === 'latest') state.latestPending = state.loadRequested;
    call({action:'history',account:model.account,key:model.selected,kind});
  };
  const acknowledge = () => {
    const model = state.model;
    if (!model?.connected || state.active === false || model.active === false || document.hidden || !state.following || !bottom()
      || model.hasLater || state.needInitial || state.restoring || state.latestPending || model.loading || model.error || !model.initialized) return;
    const through = model.lastArrival || 0, key = context(model);
    if (through > (state.acked.get(key) || 0)) {
      state.acked.set(key, through); call({action:'ack',account:model.account,key:model.selected,through});
    }
  };
  state.update = model => {
    if (state.disposed || !model || model.sequence != null && model.sequence <= state.sequence) return;
    state.sequence = model.sequence ?? state.sequence + 1;
    const previous = state.model, switched = context(previous) !== context(model);
    let position = anchor();
    if (switched) {
      savePosition(true); state.closeImagePreview(); state.image = null; state.reply = null; state.latestPending = null;
      state.loadRequested = null; state.cards.clear(); content.replaceChildren();
      position = state.positions.get(context(model)) || model.position;
      state.restoring = position && !position.bottom ? position : null;
      state.following = !position || position.bottom; state.needInitial = Boolean(model.selected);
    }
    if (previous?.connected === false && model.connected && !switched) state.needInitial = true;
    state.model = model;
    state.active = model.active !== false;
    for (const [name, value] of Object.entries(model.theme || {})) host.style.setProperty('--reader-' + name, value);
    connection.textContent = model.status || ''; status.textContent = model.error || '';
    const selected = (model.conversations || []).find(chat => chat.key === model.selected);
    heading.textContent = 'AGENT · ' + (selected?.name || '消息');
    const optionsSignature = JSON.stringify(model.conversations);
    if (state.optionsSignature !== optionsSignature) {
      state.optionsSignature = optionsSignature; select.replaceChildren();
      for (const chat of model.conversations || []) {
        const option = make('option', '', (chat.group ? '群 · ' : '') + chat.name + (chat.unread ? ' · ' + chat.unread + (chat.atLeast ? '+' : '') : ''), select);
        option.value = chat.key;
      }
      renderContacts();
    }
    select.value = model.selected || '';
    if (!panel.hidden) renderContacts();
    if (state.loadRequested && state.loadRequested.context === context(model) && (model.revision || 0) > state.loadRequested.revision && !model.loading) {
      const completed = state.loadRequested; state.loadRequested = null;
      if (completed.kind === 'initial') state.needInitial = false;
      if (state.latestPending === completed) {
        state.latestPending = null;
        if (!model.error && !model.hasLater) { state.following = true; state.restoring = null; position = null; }
      }
    }
    if (model.hasLater) state.following = false;
    const messages = new Map((model.messages || []).map(m => [m.id,m]));
    for (const id of state.cards.keys()) if (!messages.has(id)) state.cards.delete(id);
    let cursor = content.firstElementChild, foundDivider = false;
    for (const message of messages.values()) {
      const divider = !foundDivider && selected?.unread > 0 && message.arrival > (state.acked.get(context(model)) || 0);
      if (divider) foundDivider = true;
      const node = renderMessage(message, messages, divider);
      if (cursor === node) cursor = cursor.nextElementSibling; else content.insertBefore(node, cursor);
    }
    while (cursor) { const next = cursor.nextElementSibling; cursor.remove(); cursor = next; }
    empty.hidden = messages.size > 0;
    empty.textContent = !model.connected ? '在桥接端登录 QQ，再点击重连。' : model.selected ? '当前会话尚无可显示的消息。' : '暂无会话，可点击“会话”刷新列表。';
    if (state.restoring && messages.has(state.restoring.id)) { position = state.restoring; state.restoring = null; }
    else if (state.restoring && model.exhausted && !model.loading && !state.needInitial) {
      position = state.restoring; state.restoring = null; status.textContent ||= '上次阅读的消息未在返回范围中，可在 QQ 中查看。';
    }
    restore(state.following ? null : state.restoring || position);
    if (state.reply && messages.has(state.reply.target)) {
      const node = state.cards.get(state.reply.target)?.node;
      if (node) { state.following = false; viewport.scrollTop += node.getBoundingClientRect().top - viewport.getBoundingClientRect().top - 12; state.lastTop = viewport.scrollTop; }
      state.reply = null;
    } else if (state.reply && (model.error || !model.connected)) state.reply = null;
    for (const quote of content.querySelectorAll('.quote')) quote.disabled = state.reply?.source === quote.dataset.source;
    if (state.image) {
      const wanted = state.image, segment = messages.get(wanted.id)?.segments?.[wanted.slot];
      if (segment?.url && context(model) === wanted.context) {
        const card = state.cards.get(wanted.id)?.node.querySelector('[data-slot="' + wanted.slot + '"]');
        state.image = null; if (card && model.active !== false && !document.hidden) state.openImagePreview(card);
      } else if (segment?.error) { status.textContent = segment.error; state.image = null; }
    }
    history.disabled = !model.connected || Boolean(model.loading) || Boolean(model.exhausted);
    history.textContent = model.loading && model.loadKind !== 'latest' ? '正在加载消息…'
      : model.exhausted ? '暂未返回更早消息'
      : '↑ 上滑加载更早消息';
    latest.disabled = !model.connected || Boolean(model.loading) || Boolean(state.latestPending);
    latest.textContent = state.latestPending || model.loading && model.loadKind === 'latest' ? '正在加载最新消息…'
      : selected?.unread ? (selected.atLeast ? '至少 ' : '') + selected.unread + ' 条新消息 ↓' : '回到最新消息';
    refresh.disabled = !model.connected || Boolean(model.loading);
    if (state.active && !document.hidden && model.connected && model.selected && !model.loading && !model.error && !state.loadRequested) {
      if (state.needInitial) requestHistory('initial');
      else if (state.restoring && !model.exhausted) requestHistory('earlier');
    }
    acknowledge(); savePosition();
  };
  const choose = key => {
    if (!key || key === state.model?.selected) return;
    savePosition(true); call({action:'select',account:state.model?.account,key});
  };
  const cancelLatest = () => {
    if (!state.latestPending) return;
    state.latestPending = null;
    call({action:'cancelLatest',account:state.model.account,key:state.model.selected});
  };
  select.onchange = () => choose(select.value);
  showConversations.onclick = () => { panel.hidden = !panel.hidden; if (!panel.hidden) { renderContacts(); search.focus(); } };
  search.oninput = renderContacts;
  contacts.onclick = event => { const target = event.target.closest('[data-conversation]'); if (target) choose(target.dataset.conversation); };
  reloadContacts.onclick = () => call({action:'contacts'});
  reconnect.onclick = () => { state.loadRequested = null; state.latestPending = null; call({action:'reconnect'}); };
  settings.onclick = () => call({action:'settings'});
  refresh.onclick = () => { state.needInitial = false; state.restoring = null; state.loadRequested = null; requestHistory('refresh'); };
  latest.onclick = () => requestHistory('latest');
  history.onclick = () => { state.following = false; requestHistory('earlier'); };
  viewport.addEventListener('scroll', () => {
    const before = state.lastTop, top = viewport.scrollTop; state.lastTop = top;
    if (top < before) { state.following = false; cancelLatest(); }
    else if (top > before && bottom() && !state.model?.hasLater) state.following = true;
    savePosition(); acknowledge();
    if (top < before && top < 100) requestHistory('earlier');
    if (top > before && bottom() && state.model?.hasLater) requestHistory('later');
  }, {passive:true});
  viewport.addEventListener('wheel', event => {
    if (event.ctrlKey) return;
    if (event.deltaY < 0) { state.following = false; cancelLatest(); if (viewport.scrollTop < 100) requestHistory('earlier'); }
    else if (event.deltaY > 0 && bottom() && state.model?.hasLater) requestHistory('later');
  }, {passive:true});
  content.onclick = event => {
    const retry = event.target.closest('.message-retry');
    if (retry && !retry.disabled) { call({action:'message',account:state.model.account,key:state.model.selected,id:retry.dataset.source}); return; }
    const link = event.target.closest('a');
    if (link) { event.preventDefault(); const url = safeUrl(link.href); if (url) call({action:'open',url}); return; }
    const image = event.target.closest('.image-card');
    if (image) {
      if (image.dataset.image) { state.image = null; state.openImagePreview(image); }
      else {
        state.image = {context:context(state.model),id:image.dataset.source,slot:Number(image.dataset.slot)};
        call({action:'image',account:state.model.account,key:state.model.selected,id:image.dataset.source,index:Number(image.dataset.slot)});
      }
      return;
    }
    const quote = event.target.closest('.quote');
    if (quote) {
      state.following = false; cancelLatest();
      const target = state.cards.get(quote.dataset.target)?.node;
      if (target) { viewport.scrollTop += target.getBoundingClientRect().top - viewport.getBoundingClientRect().top - 12; state.lastTop = viewport.scrollTop; savePosition(true); }
      else { state.reply = {source:quote.dataset.source,target:quote.dataset.target}; quote.disabled = true; call({action:'reply',account:state.model.account,key:state.model.selected,id:quote.dataset.source}); }
    }
  };
  const visibility = () => { if (document.hidden) { savePosition(true); state.image = null; state.closeImagePreview(); } else acknowledge(); };
  state.setActive = value => {
    state.active = Boolean(value);
    if (!state.active) { savePosition(true); state.image = null; state.closeImagePreview(); }
  };
  document.addEventListener('visibilitychange', visibility);
  state.dispose = () => {
    if (state.disposed) return;
    savePosition(true); state.disposed = true; clearTimeout(state.saveTimer); state.image = null; state.reply = null;
    document.removeEventListener('visibilitychange', visibility); state.closeImagePreview(); state.cards.clear(); host.remove();
    if (window.__happyuQq === state) delete window.__happyuQq;
  };
  return state;
})
