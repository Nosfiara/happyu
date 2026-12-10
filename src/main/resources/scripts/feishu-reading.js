((theme, previewImage, installImagePreview) => {
  // Match the messenger shell, not Feishu Docs/Meetings or arbitrary pages containing messages.
  if (window !== window.top || !document.querySelector('#root-messenger-chat, #messenger .messageList')) return false;
  const key = '__happyuAgentReading';
  let state = window[key];
  if (state && (!state.feishu || !state.host.isConnected)) { state.dispose(); state = null; }
  if (state) {
    state.previewBridge = previewImage;
    for (const [name, value] of Object.entries(theme)) state.host.style.setProperty('--reader-' + name, value);
    state.requestRefresh();
    return true;
  }
  const make = (tag, cls, text, parent) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text) node.textContent = text;
    if (tag === 'button') node.type = 'button';
    parent?.append(node);
    return node;
  };
  const clean = node => (node?.textContent || '').replace(/\s+/g, ' ').trim();
  const safeUrl = (value, image = false) => {
    if (!value || value.length > 8192) return '';
    try {
      const url = new URL(value, document.baseURI);
      if (image) url.hash = '';
      return ['https:', 'http:'].includes(url.protocol) || (image && url.protocol === 'blob:' && url.origin === location.origin)
        ? url.href : '';
    } catch (_) { return ''; }
  };
  const host = make('div'); host.id = 'happyu-agent-reading';
  host.setAttribute('role', 'region'); host.setAttribute('aria-label', 'Agent 飞书消息阅读模式');
  const shadow = host.attachShadow({mode: 'open'});
  make('style', '', `
    :host { all: initial !important; display: block !important; position: fixed !important; inset: 0 !important;
      z-index: 2147483647 !important; background: var(--reader-bg) !important; color: var(--reader-fg) !important;
      font: 13px/1.8 -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif !important; }
    * { box-sizing: border-box; } [hidden] { display: none !important; }
    ::-webkit-scrollbar { width: 8px; height: 8px; background: var(--reader-bg); }
    ::-webkit-scrollbar-track, ::-webkit-scrollbar-corner { background: var(--reader-bg); }
    ::-webkit-scrollbar-thumb { background: var(--reader-muted); border: 2px solid var(--reader-bg); border-radius: 8px; }
    ::-webkit-scrollbar-button { display: none; }
    button, select, input { font: inherit; color: var(--reader-fg); background: var(--reader-bg);
      border: 1px solid var(--reader-border); border-radius: 6px; padding: 4px 9px; }
    button { cursor: pointer; } button:hover { background: var(--reader-card); }
    button:disabled { opacity: .6; cursor: wait; }
    .shell { height: 100%; display: flex; flex-direction: column; }
    .toolbar { display: flex; flex: none; flex-wrap: wrap; align-items: center; gap: 10px; padding: 10px 14px; border-bottom: 1px solid var(--reader-border); }
    .toolbar strong { font-size: 12px; white-space: nowrap; } select { flex: 1; min-width: 120px; max-width: 100%; }
    .conversation-panel { flex: none; max-height: 42%; overflow: auto; padding: 12px; border-bottom: 1px solid var(--reader-border); }
    .conversation-panel input { width: 100%; margin-bottom: 8px; }
    .conversation-list { display: flex; flex-direction: column; gap: 5px; }
    .conversation-list button { text-align: left; overflow-wrap: anywhere; }
    .conversation-list button[aria-current="true"] { border-color: var(--reader-link); color: var(--reader-link); }
    .message-area { position: relative; display: flex; flex: 1; min-height: 0; }
    .viewport { flex: 1; min-width: 0; min-height: 0; overflow: auto; overflow-anchor: none; overscroll-behavior: contain; }
    .thread { max-width: 860px; margin: auto; padding: 18px 18px 84px; }
    .heading { margin-bottom: 18px; color: var(--reader-muted); font-size: 11px; letter-spacing: 1px; }
    .history { display: block; margin: 0 auto 20px; color: var(--reader-muted); font-size: 12px; }
    .message { display: grid; grid-template-columns: 25px minmax(0, 1fr); gap: 10px; margin: 0 0 18px; overflow-wrap: anywhere; }
    .avatar { border: 1px solid var(--reader-border); color: var(--reader-link); text-align: center; border-radius: 7px; height: 25px; line-height: 23px; }
    .meta { display: flex; gap: 10px; align-items: baseline; margin-bottom: 5px; font-size: 11px; color: var(--reader-muted); }
    .author { color: var(--reader-link); font-size: 12px; } .time { margin-left: auto; white-space: nowrap; }
    .body { white-space: pre-wrap; } .body p { margin: 0 0 8px; } .body a { color: var(--reader-link); }
    .body pre { overflow: auto; padding: 10px; background: var(--reader-card); border-radius: 6px; }
    .self { margin-left: 30px; } .self .bubble { border: 1px solid var(--reader-border); border-radius: 10px 10px 3px 10px; padding: 10px 12px; background: var(--reader-card); }
    .quote { display: block; width: 100%; white-space: pre-wrap; text-align: left; margin-bottom: 9px; padding: 6px 10px;
      border: 0; border-left: 2px solid var(--reader-link); border-radius: 3px; color: var(--reader-muted); background: var(--reader-card); }
    .reply-count { color: var(--reader-muted); font-size: 11px; margin-top: 5px; }
    .image-card { display: block; width: 100%; text-align: left; margin: 8px 0; color: var(--reader-link); background: var(--reader-card); }
    .unread-divider { grid-column: 1 / -1; display: flex; align-items: center; gap: 10px; color: var(--reader-link); font-size: 12px; margin: 8px 0 12px; }
    .unread-divider::before, .unread-divider::after { content: ''; height: 1px; flex: 1; background: var(--reader-border); }
    .footer { flex: none; max-height: 25%; overflow: auto; padding: 8px 14px; border-top: 1px solid var(--reader-border); }
    .footer:has(.status:empty) { display: none; }
    .status { color: var(--reader-muted); font-size: 12px; overflow-wrap: anywhere; }
    .latest { position: absolute; right: 18px; bottom: 12px; z-index: 1; max-width: calc(100% - 36px);
      font-size: 12px; overflow-wrap: anywhere; box-shadow: 0 2px 8px #0003; }
    @media(max-width: 420px) { .toolbar { flex-wrap: wrap; gap: 6px; } .toolbar strong { width: 100%; } .self { margin-left: 12px; } }
  `, shadow);
  const shell = make('div', 'shell', '', shadow), toolbar = make('div', 'toolbar', '', shell);
  make('strong', '', 'Agent · 消息', toolbar);
  const select = make('select', '', '', toolbar); select.setAttribute('aria-label', '切换会话');
  const conversationsButton = make('button', '', '会话', toolbar);
  const refresh = make('button', '', '刷新消息', toolbar);
  const panel = make('section', 'conversation-panel', '', shell); panel.hidden = true;
  const search = make('input', '', '', panel); search.type = 'search'; search.placeholder = '筛选已加载会话'; search.setAttribute('aria-label', '筛选会话');
  const conversationList = make('div', 'conversation-list', '', panel);
  const moreConversations = make('button', '', '加载更多会话', panel);
  const messageArea = make('div', 'message-area', '', shell);
  const viewport = make('div', 'viewport', '', messageArea), thread = make('main', 'thread', '', viewport);
  const title = make('div', 'heading', 'AGENT · 消息', thread);
  const history = make('button', 'history', '↑ 上滑加载更早消息', thread);
  const content = make('article', 'content', '', thread); content.tabIndex = -1;
  const footer = make('div', 'footer', '', shell), status = make('span', 'status', '', footer);
  status.setAttribute('role', 'status');
  const latest = make('button', 'latest', '回到最新消息', messageArea);
  const pageStyle = make('style', '', 'html[data-happyu-agent-reading] { overflow: hidden !important; }');
  state = {feishu: true, host, viewport, content, title, status, disposed: false, previewBridge: previewImage,
    conversations: new Map(), feeds: new Map(), inertRoots: new Map(), originalFocus: document.activeElement,
    originalScrolls: new Map(), context: null, timer: null, messageSnapshots: new WeakMap(), dirtyMessages: new WeakSet()};
  window[key] = state;
  let positions = {};
  // Only IDs/offsets, never names or message contents. sessionStorage keeps this local to this browser tab.
  const storageKey = 'happyu.feishu.reading-position.v1';
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey) || '{}');
    if (saved && typeof saved === 'object' && !Array.isArray(saved)) positions = Object.fromEntries(Object.entries(saved).slice(-30)
      .filter(([id, p]) => id.length < 256 && p && typeof p.id === 'string' && Number.isFinite(p.offset)
        && Number.isFinite(p.top) && Number.isFinite(p.nativeTop)));
  } catch (_) { /* Restricted storage is optional. */ }
  const persist = () => {
    clearTimeout(state.saveTimer); state.saveTimer = null;
    try { sessionStorage.setItem(storageKey, JSON.stringify(Object.fromEntries(Object.entries(positions).slice(-30)))); } catch (_) { /* Full/disabled storage. */ }
  };
  const isolate = () => {
    for (const [node, value] of state.inertRoots) if (node.parentElement !== document.documentElement) {
      if (value === null) node.removeAttribute('inert'); else node.setAttribute('inert', value);
      state.inertRoots.delete(node);
    }
    for (const node of document.documentElement.children) {
      if (node === host || node === pageStyle || node.matches('head, script, style, link, meta')) continue;
      if (!state.inertRoots.has(node)) state.inertRoots.set(node, node.getAttribute('inert'));
      if (!node.inert) node.inert = true;
    }
  };
  const guardFocus = event => { if (!event.composedPath().includes(host)) select.focus({preventScroll: true}); };
  const current = () => state.conversations.get(state.context);
  const messenger = () => document.querySelector('#root-messenger, #root-messenger-chat, #messenger');
  const feedScroller = () => messenger()?.querySelector('.feed-main-list');
  const liveFeed = id => [...messenger()?.querySelectorAll('[data-feed-id]') || []].find(n => n.getAttribute('data-feed-id') === id);
  const nativeList = () => document.querySelector('#root-messenger-chat .chat-tabPanel-active .messageList, #root-messenger-chat .messageList, #messenger .messageList');
  const nativeScroller = () => nativeList()?.querySelector('.scroller') || null;
  const atBottom = () => viewport.scrollHeight - viewport.clientHeight - viewport.scrollTop < 48;
  const anchor = () => {
    const top = viewport.getBoundingClientRect().top;
    for (const node of content.children) {
      const rect = node.getBoundingClientRect();
      if (rect.bottom > top + 2) return {id: node.dataset.messageId, offset: rect.top - top};
    }
    return {id: '', offset: 0};
  };
  const savePosition = () => {
    const chat = current(); if (!chat || state.pendingSwitch || state.restoringPosition) return;
    const visible = anchor();
    chat.position = {...visible, top: viewport.scrollTop, bottom: atBottom(),
      nativeTop: chat.messages.get(visible.id)?.nativeTop ?? nativeScroller()?.scrollTop ?? 0};
    positions[state.context] = chat.position;
    clearTimeout(state.saveTimer); state.saveTimer = setTimeout(persist, 250);
  };
  const restorePosition = position => {
    const node = position && [...content.children].find(node => node.dataset.messageId === position.id);
    if (!position || position.bottom) viewport.scrollTop = viewport.scrollHeight;
    else if (node) viewport.scrollTop += node.getBoundingClientRect().top - viewport.getBoundingClientRect().top - position.offset;
    else viewport.scrollTop = position.top;
    state.lastTop = viewport.scrollTop;
  };
  const scrollNative = (top, target = nativeScroller()) => {
    if (!target) return false;
    if (!state.originalScrolls.has(target)) state.originalScrolls.set(target, target.scrollTop);
    // Detached/rebuilt virtual list scrollers must not keep the site's old DOM alive.
    for (const node of state.originalScrolls.keys()) if (!node.isConnected) state.originalScrolls.delete(node);
    const previous = target.scrollTop;
    target.scrollTop = top;
    if (target.scrollTop === previous) target.dispatchEvent(new Event('scroll'));
    return true;
  };
  const endHistory = error => {
    clearTimeout(state.historyTimer); state.historyTimer = null; state.loading = false;
    history.disabled = false; history.textContent = '↑ 上滑加载更早消息';
    state.historyFailure = error ? state.context : null;
    if (error) status.textContent = error;
  };
  const loadHistory = () => {
    if (state.loading || state.pendingSwitch || state.restoringPosition || document.hidden || !current()) return;
    savePosition(); status.textContent = '';
    const chat = current();
    state.historyBefore = chat.first; state.loading = true; history.disabled = true;
    state.historyContext = state.context;
    history.textContent = '正在加载更早消息…';
    if (!scrollNative(0)) { endHistory('当前会话的消息列表尚未就绪。'); return; }
    state.historyTimer = setTimeout(() => endHistory('暂未收到更早消息，可能已到最早记录，可再次上滑重试。'), 8000);
    state.requestRefresh();
  };
  const updateLatest = () => {
    const chat = current();
    latest.textContent = chat?.unread ? (chat.unreadAtLeast ? '至少 ' : '') + chat.unread + ' 条新消息 ↓' : '回到最新消息';
    latest.title = chat?.unreadAtLeast ? '原页面尚未给出完整数量，当前显示已确认的最少条数' : '查看最新消息';
  };
  const markRead = chat => {
    if (!chat) return;
    chat.unread = 0; chat.unreadAtLeast = false; chat.ackNative = chat.nativeToken; chat.feedTotal = null;
  };
  const jumpLatest = () => {
    if (state.pendingSwitch) return;
    markRead(current());
    endHistory(); status.textContent = ''; state.restoringPosition = null; clearTimeout(state.positionTimer);
    updateLatest();
    viewport.scrollTop = viewport.scrollHeight;
    state.lastTop = viewport.scrollTop;
    scrollNative(nativeScroller()?.scrollHeight || 0);
    savePosition(); state.requestRefresh();
  };
  const captureFeeds = () => {
    const active = messenger()?.querySelector('[data-feed-id]:has([data-feed-active="true"]), [data-feed-id][data-feed-active="true"]');
    const selectedId = active?.getAttribute('data-feed-id');
    const scroll = feedScroller();
    for (const node of messenger()?.querySelectorAll('[data-feed-id]') || []) {
      const id = node.getAttribute('data-feed-id');
      const main = node.querySelector('.a11y_feed_card_main');
      // The first leaf in the feed title excludes preview text, time and tags (e.g. "机器人").
      const titleNode = main?.firstElementChild?.firstElementChild;
      const name = clean(node.querySelector('[data-feed-name], .feed-card-name, ._2b17aec6') || titleNode) || '会话';
      if (!id || id.length > 255 || !main) continue;
      const badgeNode = node.querySelector('[data-unread-count], .ud__badge__badge__content');
      const badge = badgeNode?.getAttribute('data-unread-count') || clean(badgeNode);
      const preview = clean(main.lastElementChild);
      const nativeTop = scroll ? scroll.scrollTop + node.getBoundingClientRect().top - scroll.getBoundingClientRect().top : 0;
      state.feeds.set(id, {id, name, badge, preview, nativeTop});
    }
    // Cache labels/IDs for previously loaded conversations; always resolve their live control before clicking.
    while (state.feeds.size > 300) state.feeds.delete(state.feeds.keys().next().value);
    const signature = JSON.stringify([...state.feeds.values()].map(f => [f.id, f.name, f.badge, f.id === selectedId]));
    if (signature !== state.feedSignature) {
      state.feedSignature = signature;
      select.replaceChildren();
      for (const feed of state.feeds.values()) {
        const option = make('option', '', feed.name + (feed.badge ? ' · ' + feed.badge : ''), select);
        option.value = feed.id;
      }
      select.value = selectedId || state.context || '';
      renderConversations();
    }
    return selectedId;
  };
  const renderConversations = () => {
    conversationList.replaceChildren();
    for (const feed of state.feeds.values()) {
      if (!feed.name.toLowerCase().includes(search.value.toLowerCase())) continue;
      const button = make('button', '', feed.name + (feed.badge ? ' · ' + feed.badge : ''), conversationList);
      button.dataset.conversation = feed.id;
      button.setAttribute('aria-current', String(feed.id === state.context));
    }
  };
  const sourceIds = list => new Set([...list?.querySelectorAll('.js-message-item.message-item') || []].map(n => n.id).filter(Boolean));
  const beginSwitch = pending => {
    clearTimeout(state.switchTimer);
    state.failedSwitch = null; state.pendingSwitch = pending; select.disabled = true;
    state.switchTimer = setTimeout(() => {
      // Keep the old-message fence for a late response, without keeping a blocking wait alive.
      state.failedSwitch = state.pendingSwitch; state.pendingSwitch = null; state.switchTimer = null;
      select.disabled = false; select.value = state.context || '';
      status.textContent = '会话尚未加载完成，请重试。'; state.requestRefresh();
    }, 10000);
  };
  const switchConversation = id => {
    if (state.pendingSwitch || (id === state.context && !state.failedSwitch)) return;
    const feed = state.feeds.get(id);
    const node = liveFeed(id);
    if (!feed) return;
    savePosition(); persist(); endHistory();
    const oldIds = sourceIds(nativeList());
    // Returning after a failed switch may already show this chat's rows, or the other chat's late response.
    if (id === state.context) for (const knownId of current()?.nativeIds || []) oldIds.delete(knownId);
    beginSwitch({id, oldIds, waitingFeed: !node});
    status.textContent = '';
    // Only the conversation row is activated, never message actions or composer controls.
    if (node) (node.querySelector('.a11y_feed_card_item') || node).click();
    else scrollNative(feed.nativeTop, feedScroller());
    panel.hidden = true; state.requestRefresh();
  };
  // Build a sanitized message body. Never clone the site's controls, React attributes or editable inputs.
  const copyBody = (source, output) => {
    if (!source) return;
    let visited = 0, chars = 0;
    const walk = (node, parent, depth) => {
      if (++visited > 2500 || chars > 30000 || depth > 40) return;
      if (node.nodeType === Node.TEXT_NODE) {
        const text = node.nodeValue.slice(0, Math.max(0, 30000 - chars));
        parent.append(document.createTextNode(text)); chars += text.length; return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE || node.matches('script,style,iframe,button,input,textarea,select,[contenteditable="true"],.height-limit-btn,.message-header,.message-metas-theme')) return;
      if (node.matches('img')) {
        if (node.matches('.larkw-emoji__img, [data-lark-emoji-key], .emoji') || node.closest('.larkw-emoji__wrapper')) {
          parent.append(document.createTextNode(node.alt || '[表情]')); return;
        }
        const url = safeUrl(node.getAttribute('data-src') || node.currentSrc || node.getAttribute('src'), true);
        const button = make('button', 'image-card', '▧ imageView · ' + (node.alt || '图片'), parent);
        if (url) button.dataset.image = url; else button.disabled = true;
        return;
      }
      if (node.matches('video, audio, canvas, svg')) return;
      let next = parent;
      if (node.tagName === 'A') {
        const href = safeUrl(node.getAttribute('href'));
        if (href) { next = make('a', '', '', parent); next.href = href; next.rel = 'noopener noreferrer'; }
      } else if (/^(P|DIV|BR|PRE|CODE|UL|OL|LI|B|STRONG|I|EM|BLOCKQUOTE)$/.test(node.tagName)) next = make(node.tagName.toLowerCase(), '', '', parent);
      for (const child of node.childNodes) { if (visited >= 2500 || chars >= 30000) break; walk(child, next, depth + 1); }
    };
    walk(source, output, 0);
  };
  const readMessage = (node, author, previous) => {
    const id = node.id || node.closest('[data-id]')?.getAttribute('data-id'); if (!id) return null;
    const scroll = nativeScroller(), row = node.closest('.messageList-row-wrapper') || node;
    const nativeTop = scroll ? Math.max(0, scroll.scrollTop + row.getBoundingClientRect().top - scroll.getBoundingClientRect().top) : 0;
    const rawBadge = node.getAttribute('data-badge-count');
    const badge = rawBadge !== null && /^\d+$/.test(rawBadge) ? Number(rawBadge) : null;
    const snapshot = state.messageSnapshots.get(node);
    if (snapshot && snapshot === previous && !state.dirtyMessages.has(node)) { snapshot.nativeTop = nativeTop; snapshot.badge = badge; return snapshot; }
    state.dirtyMessages.delete(node);
    const self = node.matches('.message-self, .message-is-self') || !node.matches('.message-not-self');
    const name = (clean(node.querySelector('.message-info-name')) || (self ? '我' : previous?.author || author || '成员')).slice(0, 500);
    const time = clean(node.querySelector('.message-timestamp')).slice(0, 200);
    const quoteName = clean(node.querySelector('.referencePreviewTitle__name')).replace(/[:：]\s*$/, '').trim().slice(0, 500);
    const quoteText = clean(node.querySelector('.referencePreviewTitle__message')).slice(0, 4000);
    const quoteId = node.querySelector('[data-reply-message-id]')?.getAttribute('data-reply-message-id') || '';
    const count = clean(node.querySelector('.reply-meta-tips .tips-description'));
    const rawPosition = node.getAttribute('data-position'), position = rawPosition === null ? NaN : Number(rawPosition);
    const body = make('div', 'body');
    copyBody(node.querySelector('.message-content') || node.querySelector('.message-text'), body);
    if (!clean(body) && !body.querySelector('[data-image]')) body.textContent = node.matches('.sticker-message') ? '[表情]' : '[非文本消息]';
    const signature = JSON.stringify([name, time, self, quoteName, quoteText, quoteId, count, body.innerHTML]);
    if (previous?.signature === signature) {
      const result = {...previous, position, nativeTop, badge}; state.messageSnapshots.set(node, result); return result;
    }
    const card = make('section', 'message' + (self ? ' self' : '')); card.dataset.messageId = id;
    make('div', 'avatar', self ? '›' : '✦', card);
    const bubble = make('div', 'bubble', '', card), meta = make('div', 'meta', '', bubble);
    make('span', 'author', name, meta); make('span', '', self ? 'YOU' : 'AGENT', meta); make('span', 'time', time, meta);
    if (quoteName || quoteText) {
      const quote = make('button', 'quote', '↳ 回复 ' + (quoteName || '消息') + (quoteText ? '\n' + quoteText : ''), bubble);
      quote.dataset.quoteId = quoteId; quote.dataset.quoteAuthor = quoteName; quote.dataset.quoteText = quoteText;
      quote.title = '定位已加载的原消息';
    }
    bubble.append(body); if (count) make('div', 'reply-count', count, bubble);
    const result = {id, author: name, position, nativeTop, badge, signature, node: card, text: clean(body), quoteName, quoteText};
    state.messageSnapshots.set(node, result); return result;
  };
  const reconcile = chat => {
    let cursor = content.firstElementChild;
    for (const message of chat.messages.values()) {
      if (message.node === cursor) cursor = cursor.nextElementSibling;
      else content.insertBefore(message.node, cursor);
    }
    while (cursor) { const next = cursor.nextElementSibling; cursor.remove(); cursor = next; }
  };
  const parseCount = value => {
    const match = String(value || '').replace(/,/g, '').match(/^\D*(\d+)(\s*\+)?[^\d]*$/);
    if (!match) return null;
    const count = Number(match[1]);
    return Number.isSafeInteger(count) ? {count, atLeast: Boolean(match[2])} : null;
  };
  const nativeCount = list => {
    const container = list.closest('.messageContainer') || list.parentElement;
    // Only the downward new-message tip is a total. Upward @mention/history tips are unrelated.
    for (const tip of [...container.querySelectorAll('.messageTip__countTip--bottom, [data-new-message-count]')].slice(0, 24)) {
      if (tip.matches('[hidden], [aria-hidden="true"], .messageTip__countTip--hidden, .fadeOut') || tip.className.includes('--fadeOut')) continue;
      const style = getComputedStyle(tip);
      if (style.display === 'none' || style.visibility === 'hidden' || !tip.getClientRects().length) continue;
      const count = parseCount(tip.getAttribute('data-new-message-count') || clean(tip.querySelector('.messageTip__countTipText') || tip));
      if (count) return count;
    }
    return null;
  };
  const nativeBoundary = (chat, list) => {
    const marker = list.querySelector('.js-message-item.show-new-message-hint');
    if (marker) {
      const rawPosition = marker.getAttribute('data-position'), rawBadge = marker.getAttribute('data-badge-count');
      chat.boundary = {id: marker.id, position: rawPosition !== null ? Number(rawPosition) : NaN,
        badge: rawBadge !== null && /^\d+$/.test(rawBadge) ? Number(rawBadge) : null};
    } else if (chat.boundary && [...list.querySelectorAll('.js-message-item')].some(n => n.id === chat.boundary.id)) {
      // An explicitly cleared marker disappears; virtualization alone must retain the boundary.
      chat.boundary = null;
    }
  };
  const renderBoundary = chat => {
    const boundary = chat.boundary;
    const target = boundary && (chat.messages.get(boundary.id) || [...chat.messages.values()]
      .find(m => Number.isFinite(boundary.position) && m.position >= boundary.position));
    if (chat.dividerCard && chat.dividerCard !== target?.node) chat.dividerCard.querySelector('.unread-divider')?.remove();
    chat.dividerCard = target?.node;
    if (target && !target.node.querySelector('.unread-divider')) {
      const divider = make('div', 'unread-divider', '以下为新消息');
      divider.setAttribute('role', 'separator'); divider.setAttribute('aria-label', '飞书原生新消息分界');
      target.node.prepend(divider);
    }
    return target;
  };
  const updateUnread = (chat, list, {following, added, oldBadge}) => {
    const feed = state.feeds.get(state.context), count = nativeCount(list);
    const previewChanged = chat.preview !== undefined && feed?.preview !== chat.preview;
    const badgeChanged = chat.feedBadge !== undefined && feed?.badge !== chat.feedBadge;
    const feedCount = parseCount(feed?.badge);
    if (previewChanged || badgeChanged) chat.feedTotal = feedCount?.count > 0 ? feedCount : null;
    const nativeToken = JSON.stringify(count);
    chat.nativeToken = nativeToken;
    let additions = added;
    if (oldBadge !== null && chat.seenBadge !== undefined && chat.seenBadge > oldBadge && added) additions = chat.seenBadge - oldBadge;
    let unread = chat.unread || 0, atLeast = chat.unreadAtLeast || false;
    // Exact native totals replace guesses; repeated hydration/edits never add the same messages again.
    if (count && chat.ackNative !== nativeToken) {
      unread = count.count;
      atLeast = count.atLeast;
    } else if (chat.feedTotal) {
      unread = chat.feedTotal.count; atLeast = chat.feedTotal.atLeast;
    } else if (additions) unread += additions;
    else if (previewChanged || badgeChanged) {
      if (feedCount && feedCount.count > 0) { unread = feedCount.count; atLeast = feedCount.atLeast; }
      else if (previewChanged) { unread = Math.max(1, unread); atLeast = true; }
    } else if (!chat.initialized && chat.boundary) {
      const first = chat.boundary.badge;
      const loaded = [...chat.messages.values()].filter(m => m.id === chat.boundary.id || Number.isFinite(chat.boundary.position) && m.position >= chat.boundary.position).length;
      unread = feedCount?.count > 0 ? feedCount.count
        : first !== null && chat.seenBadge !== undefined ? Math.max(0, chat.seenBadge - first + 1) : loaded;
      atLeast = feedCount?.count > 0 ? feedCount.atLeast : true;
      if (feedCount?.count > 0) chat.feedTotal = feedCount;
    }
    chat.preview = feed?.preview; chat.feedBadge = feed?.badge; chat.initialized = true;
    chat.unread = unread; chat.unreadAtLeast = atLeast;
    if (following) markRead(chat);
    return previewChanged;
  };
  state.refresh = () => {
    state.timer = null; if (state.disposed || document.hidden) return;
    isolate();
    const selected = captureFeeds(), list = nativeList();
    if (state.pendingSwitch?.waitingFeed) {
      const node = liveFeed(state.pendingSwitch.id);
      if (node) {
        state.pendingSwitch.waitingFeed = false;
        (node.querySelector('.a11y_feed_card_item') || node).click();
        state.requestRefresh();
      }
      return;
    }
    const header = clean(document.querySelector('.chatWindow_chatName, .chatWindow_header_title'));
    const id = selected || (header ? 'title:' + header : null);
    if (!id || !list) { status.textContent = '请在飞书消息中选择一个会话。'; return; }
    const nodes = [...list.querySelectorAll('.js-message-item.message-item')].filter(n => n.closest('.messageList') === list);
    const switching = id !== state.context;
    if (state.pendingSwitch && id !== state.pendingSwitch.id) return;
    // A retry can return to the displayed chat; capture its live anchor before rebuilding the cards.
    const visiblePosition = switching ? null : {...anchor(), top: viewport.scrollTop, bottom: atBottom()};
    if (switching || state.pendingSwitch) {
      let pending = state.pendingSwitch || (state.failedSwitch?.id === id ? state.failedSwitch : null);
      if (!pending) {
        savePosition(); endHistory();
        beginSwitch({id, oldIds: current()?.nativeIds || new Set()});
        pending = state.pendingSwitch;
      }
      // Selection/header can update before the async message list. Never put old-chat messages in the new cache.
      if (nodes.some(n => pending.oldIds.has(n.id)) || (!nodes.length && header !== state.feeds.get(id)?.name)) {
        if (!state.pendingSwitch) select.value = state.context || '';
        return;
      }
      clearTimeout(state.switchTimer); state.switchTimer = null;
      clearTimeout(state.positionTimer);
      state.pendingSwitch = null; state.failedSwitch = null; select.disabled = false;
      state.restoringPosition = null; state.context = id; status.textContent = '';
      let chat = state.conversations.get(id);
      if (!chat) { chat = {messages: new Map(), unread: 0, position: positions[id], nativeIds: new Set()}; state.conversations.set(id, chat); }
      // Least recently visited conversation eviction, with a bounded total message cache.
      state.conversations.delete(id); state.conversations.set(id, chat);
      while (state.conversations.size > 12) state.conversations.delete(state.conversations.keys().next().value);
      content.replaceChildren(); renderConversations();
    }
    const chat = current();
    let position = switching ? chat.position : visiblePosition;
    let following = !position || position.bottom;
    nativeBoundary(chat, list);
    let author = '', added = 0;
    // These observed upper bounds survive cache eviction; evicted rows must not become new arrivals again.
    const oldLast = chat.seenPosition, oldBadge = chat.seenBadge ?? null;
    for (const node of nodes.slice(-1000)) {
      const messageId = node.id || node.closest('[data-id]')?.getAttribute('data-id');
      const message = readMessage(node, author, chat.messages.get(messageId));
      if (!message) continue;
      author = message.author;
      if (oldLast !== undefined && !chat.messages.has(message.id) && Number.isFinite(message.position) && message.position > oldLast) added++;
      if (Number.isFinite(message.position)) chat.seenPosition = Math.max(chat.seenPosition ?? -Infinity, message.position);
      if (message.badge !== null) chat.seenBadge = Math.max(chat.seenBadge ?? -Infinity, message.badge);
      chat.messages.set(message.id, message);
    }
    const sorted = [...chat.messages.values()].sort((a, b) => Number.isFinite(a.position) && Number.isFinite(b.position) ? a.position - b.position : 0);
    // Preserve a local reading window; DOM virtualization on the source never deletes cached messages.
    let characters = sorted.reduce((sum, m) => sum + m.signature.length, 0);
    if (sorted.length > 1000 || characters > 1000000) {
      const index = Math.max(0, sorted.findIndex(m => m.id === position?.id));
      const start = following ? sorted.length - 1000 : Math.max(0, Math.min(index - 100, sorted.length - 1000));
      sorted.splice(start + 1000); sorted.splice(0, start);
      characters = sorted.reduce((sum, m) => sum + m.signature.length, 0);
      while (characters > 1000000 && sorted.length > 1) {
        const removeFirst = following || sorted[sorted.length - 1].id === position?.id;
        characters -= (removeFirst ? sorted.shift() : sorted.pop()).signature.length;
      }
      status.textContent = '当前会话最多保留 1000 条消息，可上滑重新加载历史。';
    }
    chat.messages = new Map(sorted.map(m => [m.id, m]));
    chat.characters = characters;
    // Bound all retained conversations to 3000 messages without evicting the active conversation.
    let total = [...state.conversations.values()].reduce((sum, c) => sum + c.messages.size, 0);
    let totalCharacters = [...state.conversations.values()].reduce((sum, c) => sum + (c.characters || 0), 0);
    for (const [otherId, other] of state.conversations) if ((total > 3000 || totalCharacters > 3000000) && otherId !== id) {
      total -= other.messages.size; totalCharacters -= other.characters || 0; state.conversations.delete(otherId);
    }
    chat.first = sorted.find(m => Number.isFinite(m.position))?.position;
    chat.nativeIds = sourceIds(list);
    reconcile(chat);
    const boundaryMessage = renderBoundary(chat);
    if (switching && !position && boundaryMessage) {
      position = {id: boundaryMessage.id, offset: 12, top: 0, bottom: false}; following = false;
    }
    title.textContent = 'AGENT · ' + (header || state.feeds.get(id)?.name || '消息');
    select.value = selected || '';
    if (state.historyContext === id && chat.first < state.historyBefore && (state.loading || state.historyFailure === id)) {
      endHistory(); status.textContent = '';
    }
    const previewChanged = updateUnread(chat, list, {following, added, oldBadge});
    updateLatest();
    if (switching && position && !position.bottom && position.id && !chat.messages.has(position.id)) {
      state.restoringPosition = {id: position.id, position};
      scrollNative(position.nativeTop);
      clearTimeout(state.positionTimer);
      state.positionTimer = setTimeout(() => {
        state.restoringPosition = null;
        status.textContent = '上次阅读的消息尚未加载，可上滑继续查找。'; savePosition();
      }, 8000);
    }
    if (state.restoringPosition && chat.messages.has(state.restoringPosition.id)) {
      restorePosition(state.restoringPosition.position); state.restoringPosition = null;
      clearTimeout(state.positionTimer); status.textContent = '';
    } else if (!state.restoringPosition) restorePosition(following ? null : position);
    if (following && previewChanged) scrollNative(nativeScroller()?.scrollHeight || 0);
    savePosition();
  };
  state.requestRefresh = () => {
    if (state.disposed || document.hidden || state.timer !== null) return;
    state.timer = setTimeout(state.refresh, 100);
  };
  // Coalesced source changes; source-scroll position updates alone do not rebuild the message view.
  state.observer = new MutationObserver(records => {
    let relevant = false;
    for (const record of records) {
      if (record.target === host || record.target === pageStyle || (record.type === 'attributes' && record.attributeName === 'inert')) continue;
      const target = record.target.nodeType === Node.ELEMENT_NODE ? record.target : record.target.parentElement;
      if (!target) continue;
      const message = target.closest('.js-message-item');
      if (message) state.dirtyMessages.add(message);
      // Ignore animation/composer/app navigation changes outside the message and conversation surfaces.
      if (message || target.closest('.messageList, [data-feed-id], .feed-main-list, .chatWindow_header_title, .messageTip__countTip--bottom, [data-new-message-count]')
        || record.type === 'childList' && [...record.addedNodes, ...record.removedNodes].some(n => n.nodeType === Node.ELEMENT_NODE
          && (n.matches('#root-messenger-chat, #messenger, .messageList, [data-feed-id], .messageTip__countTip--bottom, [data-new-message-count]')
            || n.querySelector('.messageList, [data-feed-id], .messageTip__countTip--bottom, [data-new-message-count]')))) relevant = true;
    }
    if (relevant) state.requestRefresh();
  });
  const visibility = () => {
    if (document.hidden) { savePosition(); persist(); clearTimeout(state.timer); state.timer = null; endHistory(); state.closeImagePreview(); }
    else state.requestRefresh();
  };
  state.dispose = () => {
    if (state.disposed) return;
    savePosition(); persist(); state.disposed = true;
    for (const name of ['timer', 'historyTimer', 'switchTimer', 'positionTimer', 'saveTimer']) clearTimeout(state[name]);
    state.observer.disconnect();
    document.removeEventListener('visibilitychange', visibility);
    document.removeEventListener('focusin', guardFocus, true);
    state.closeImagePreview();
    for (const [node, top] of state.originalScrolls) if (node.isConnected) node.scrollTop = top;
    for (const [node, value] of state.inertRoots) { if (value === null) node.removeAttribute('inert'); else node.setAttribute('inert', value); }
    state.originalScrolls.clear(); state.inertRoots.clear(); state.conversations.clear(); state.feeds.clear();
    host.remove(); pageStyle.remove(); document.documentElement.removeAttribute('data-happyu-agent-reading');
    if (window[key] === state) delete window[key];
    if (state.originalFocus?.isConnected) state.originalFocus.focus({preventScroll: true});
  };
  installImagePreview(state, shadow);
  content.addEventListener('click', event => {
    const image = event.target.closest('[data-image]');
    if (image) { state.openImagePreview(image); return; }
    const quote = event.target.closest('.quote'); if (!quote) return;
    const messages = [...current().messages.values()], before = messages.findIndex(m => m.node.contains(quote));
    // Prefer an explicit target ID; quoted author+excerpt is used only when exactly one preceding message matches.
    const candidates = messages.slice(0, before).filter(m => m.author === quote.dataset.quoteAuthor && quote.dataset.quoteText
      && m.text.includes(quote.dataset.quoteText));
    const target = current().messages.get(quote.dataset.quoteId) || (candidates.length === 1 ? candidates[0] : null);
    if (!target) { status.textContent = '引用的原消息尚未加载，引用内容已显示在消息上方。'; return; }
    viewport.scrollTop += target.node.getBoundingClientRect().top - viewport.getBoundingClientRect().top - 12;
    state.lastTop = viewport.scrollTop;
    target.node.tabIndex = -1; target.node.focus({preventScroll: true}); savePosition();
  });
  viewport.addEventListener('scroll', () => {
    const previous = state.lastTop ?? viewport.scrollTop;
    const top = viewport.scrollTop; state.lastTop = top;
    savePosition(); if (atBottom()) { markRead(current()); updateLatest(); }
    if (top < previous && top < 100) loadHistory();
  }, {passive: true});
  viewport.addEventListener('wheel', event => {
    if (event.ctrlKey) return;
    if (event.deltaY < 0 && viewport.scrollTop < 100) loadHistory();
    else if (event.deltaY > 0 && atBottom()) jumpLatest();
  }, {passive: true});
  history.onclick = loadHistory; latest.onclick = jumpLatest; refresh.onclick = state.requestRefresh;
  select.onchange = () => switchConversation(select.value);
  conversationsButton.onclick = () => { panel.hidden = !panel.hidden; if (!panel.hidden) search.focus(); };
  search.oninput = renderConversations;
  conversationList.onclick = event => { const button = event.target.closest('[data-conversation]'); if (button) switchConversation(button.dataset.conversation); };
  moreConversations.onclick = () => {
    const target = feedScroller();
    if (!scrollNative((target?.scrollTop || 0) + (target?.clientHeight || 400) * .8, target)) status.textContent = '原会话列表尚未就绪。';
    state.requestRefresh();
  };
  document.documentElement.append(pageStyle, host); document.documentElement.setAttribute('data-happyu-agent-reading', '');
  for (const [name, value] of Object.entries(theme)) host.style.setProperty('--reader-' + name, value);
  isolate(); document.addEventListener('focusin', guardFocus, true); document.addEventListener('visibilitychange', visibility);
  state.observer.observe(document.documentElement, {subtree: true, childList: true, characterData: true, attributes: true,
    attributeFilter: ['data-feed-active', 'data-position', 'data-badge-count', 'data-unread-count', 'data-new-message-count', 'aria-hidden', 'hidden', 'src', 'data-src', 'class', 'inert']});
  state.refresh(); select.focus({preventScroll: true});
  return true;
})
