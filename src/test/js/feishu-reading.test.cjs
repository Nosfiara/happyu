const {test,before,after}=require('node:test');
const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {join}=require('node:path');
const {chromium}=require('playwright');
const readingScript=readFileSync(join(__dirname,'../../main/resources/scripts/agent-reading.js'),'utf8');
const imagePreview=readFileSync(join(__dirname,'../../main/resources/scripts/image-preview.js'),'utf8');
const reader=`((theme, bridge, feishu) => (${readingScript})(theme, bridge, feishu, ${imagePreview}))`;
const adapter=readFileSync(join(__dirname,'../../main/resources/scripts/feishu-reading.js'),'utf8');
const html=readFileSync(join(__dirname,'fixtures/feishu-messages.html'),'utf8');
const theme={bg:'#202124',fg:'#d4d4d4',muted:'#92979e',link:'#6ca8ff',border:'#414347',card:'#292b30'};
let browser;
before(async()=>{browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_EXECUTABLE});});
after(async()=>{await browser?.close();});
async function enable(page){await page.evaluate(({reader,adapter,theme})=>(0,eval)(reader)(theme,undefined,(0,eval)(adapter)),{reader,adapter,theme});}
async function fixture(t,body=html){
 const page=await browser.newPage({viewport:{width:538,height:760}});t.after(()=>page.close());
 await page.route('https://team.feishu.cn/messenger/',r=>r.fulfill({contentType:'text/html; charset=utf-8',body}));
 await page.goto('https://team.feishu.cn/messenger/');await enable(page);return page;
}
const root=page=>page.locator('#happyu-agent-reading');
async function settled(page){await page.waitForFunction(()=>window.__happyuAgentReading?.timer===null&&!__happyuAgentReading.pendingSwitch);}
const position=page=>page.evaluate(()=>{
 const s=__happyuAgentReading,top=s.viewport.getBoundingClientRect().top;
 const node=[...s.content.children].find(n=>n.getBoundingClientRect().bottom>top+2);
 return {id:node?.dataset.messageId,offset:node?.getBoundingClientRect().top-top,top:s.viewport.scrollTop};
});

test('Feishu shows only messages, author/time/self style, and a message-only conversation switcher',async t=>{
 const page=await fixture(t),r=root(page);
 assert.equal(await r.locator('.message').count(),20);
 assert.equal(await r.locator('.self .author').textContent(),'我');
 assert.match(await r.locator('.time').first().textContent(),/12:10/);
 const text=await r.textContent();
 for(const excluded of ['视频会议','云文档','日历','工作台','不能显示的输入区','发送消息'])assert.ok(!text.includes(excluded));
 assert.deepEqual(await r.locator('select option').allTextContents(),['研发群 · 2','设计群']);
 assert.equal(await page.evaluate(()=>document.body.inert),true);
 await r.getByRole('button',{name:'会话',exact:true}).click();
 await r.getByRole('searchbox').fill('设计');
 assert.equal(await r.locator('.conversation-list button').count(),1);
 await r.locator('.conversation-list button').click();await settled(page);
 assert.equal(await r.locator('.heading').textContent(),'AGENT · 设计群');
 assert.equal(await page.evaluate(()=>fakeFeishu.sends),0);
});

test('same-document conversation switch does not import stale rows and restores each conversation anchor',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=620);await page.waitForTimeout(80);
 const before=await position(page);
 await r.getByRole('combobox').selectOption('beta');
 await page.waitForTimeout(140);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.context),'alpha');
 assert.equal(await r.getByRole('combobox').isDisabled(),true);
 await settled(page);
 assert.ok((await r.locator('.content').textContent()).includes('beta 消息'));
 assert.ok(!(await r.locator('.content').textContent()).includes('alpha 消息'));
 await r.getByRole('combobox').selectOption('alpha');await settled(page);
 const after=await position(page);
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await page.evaluate(()=>[...__happyuAgentReading.conversations.get('beta').messages.keys()].some(id=>id.startsWith('alpha'))),false);
});

async function stallBeta(page){
 await page.clock.install();
 await page.evaluate(()=>{
  const row=document.querySelector('[data-feed-id="beta"]');
  row.onclick=()=>{
   fakeFeishu.switchAttempts=(fakeFeishu.switchAttempts||0)+1;
   fakeFeishu.active='beta';
   document.querySelectorAll('[data-feed-active]').forEach(n=>n.dataset.feedActive=String(n.closest('[data-feed-id]')===row));
   document.querySelector('.chatWindow_chatName').textContent='设计群';
   if(fakeFeishu.allowSwitch)fakeFeishu.render('beta');
  };
 });
}

test('a conversation switch timeout remains unlocked across refreshes and the failed conversation can be retried',async t=>{
 const page=await fixture(t),r=root(page);await stallBeta(page);
 await r.getByRole('combobox').selectOption('beta');await page.clock.runFor(10400);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.pendingSwitch),null);
 assert.equal(await r.getByRole('combobox').isDisabled(),false);
 assert.equal(await r.getByRole('combobox').inputValue(),'alpha');
 assert.match(await r.locator('.status').textContent(),/请重试/);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.context),'alpha');
 await r.getByRole('button',{name:'刷新消息',exact:true}).click();await page.clock.runFor(10500);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.pendingSwitch),null,'refresh cannot recreate an endless wait');
 await page.evaluate(()=>fakeFeishu.allowSwitch=true);
 await r.getByRole('combobox').selectOption('beta');await page.clock.runFor(400);
 assert.equal(await page.evaluate(()=>fakeFeishu.switchAttempts),2);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.context),'beta');
 assert.equal(await r.locator('.status').textContent(),'');
 assert.ok(!(await r.locator('.content').textContent()).includes('alpha 消息'));
});

test('native conversation selection also times out and late messages can still finish without a blocking wait',async t=>{
 const page=await fixture(t),r=root(page);await stallBeta(page);
 await page.evaluate(()=>document.querySelector('[data-feed-id="beta"]').click());
 await page.clock.runFor(10400);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.pendingSwitch),null);
 assert.equal(await r.getByRole('combobox').isDisabled(),false);
 assert.match(await r.locator('.status').textContent(),/请重试/);
 await page.evaluate(()=>fakeFeishu.render('beta'));await page.clock.runFor(300);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.context),'beta');
 assert.equal(await page.evaluate(()=>__happyuAgentReading.pendingSwitch),null);
 assert.equal(await r.locator('.status').textContent(),'');
 assert.ok(!(await r.locator('.content').textContent()).includes('alpha 消息'));
});

for(const lateResponse of [false,true])test(`returning to the same conversation after a timeout preserves the historical anchor (${lateResponse?'late foreign rows':'original rows'})`,async t=>{
 const page=await fixture(t),r=root(page);await stallBeta(page);
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=620);await page.clock.runFor(80);
 await page.evaluate(()=>fakeFeishu.append(30));await page.clock.runFor(200);
 assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓');
 const before=await position(page);
 await r.getByRole('combobox').selectOption('beta');await page.clock.runFor(10400);
 // A late response is mounted just before the user returns, before the adapter's coalesced refresh.
 if(lateResponse)await page.evaluate(()=>fakeFeishu.render('beta'));
 await r.getByRole('button',{name:'会话',exact:true}).click();
 await r.locator('[data-conversation="alpha"]').click();await page.clock.runFor(150);
 assert.ok(!(await r.locator('.content').textContent()).includes('beta 消息'));
 await page.clock.runFor(450);
 assert.equal(await page.evaluate(()=>fakeFeishu.active),'alpha');
 assert.equal(await page.evaluate(()=>__happyuAgentReading.context),'alpha');
 assert.equal(await page.evaluate(()=>__happyuAgentReading.pendingSwitch),null);
 assert.equal(await r.locator('.status').textContent(),'');
 assert.equal(await r.getByRole('combobox').isDisabled(),false);
 const after=await position(page);
 assert.equal(after.id,before.id);
 assert.ok(Math.abs(after.offset-before.offset)<2,'the same visible message keeps its pixel offset');
 assert.ok(Math.abs(after.top-before.top)<2,'returning to the original conversation must not jump to the bottom');
 assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓','restoring history must not acknowledge unread messages');
 await page.clock.runFor(500);
 const saved=await page.evaluate(()=>JSON.parse(sessionStorage.getItem('happyu.feishu.reading-position.v1')).alpha);
 assert.equal(saved.id,before.id);assert.equal(saved.bottom,false);
});

test('upward history loading is single-flight, retains old messages and preserves the viewport anchor',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{fakeFeishu.historyEnabled=true;__happyuAgentReading.viewport.scrollTop=25;});
 await page.waitForTimeout(50);const before=await position(page);
 await r.locator('.viewport').hover();await page.mouse.wheel(0,-10);await page.mouse.wheel(0,-10);
 await page.waitForFunction(()=>__happyuAgentReading.content.children.length===30&&!__happyuAgentReading.loading);
 const after=await position(page);
 assert.equal(await page.evaluate(()=>fakeFeishu.historyRequests),1);
 const retainedOffset=await page.evaluate(id=>{const s=__happyuAgentReading,n=[...s.content.children].find(n=>n.dataset.messageId===id);
  return n.getBoundingClientRect().top-s.viewport.getBoundingClientRect().top;},before.id);
 assert.ok(Math.abs(retainedOffset-before.offset)<25,'The same visible message keeps its position while the wheel moves at most 20px');
 assert.equal(await r.locator('.message').count(),30);
 // Virtualization removes the source's old rows but the reader keeps its already loaded history.
 await page.evaluate(()=>fakeFeishu.render('alpha',20,30));await settled(page);await page.waitForTimeout(180);
 assert.equal(await r.locator('.message').count(),30);
 assert.equal(await r.locator('.status').textContent(),'');
});

test('new messages preserve a historical reading position and announce unread messages; bottom readers follow',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=500);await page.waitForTimeout(60);
 const before=await position(page);
 await page.evaluate(()=>fakeFeishu.append(30));
 await page.waitForFunction(()=>__happyuAgentReading.content.children.length===21);
 const after=await position(page);
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓');
 await r.locator('.latest').click();await page.evaluate(()=>fakeFeishu.append(31));
 await page.waitForFunction(()=>__happyuAgentReading.content.children.length===22);
 assert.ok(await page.evaluate(()=>{const v=__happyuAgentReading.viewport;return v.scrollHeight-v.clientHeight-v.scrollTop<2;}));
 assert.equal(await r.locator('.latest').textContent(),'回到最新消息');
});

for(const badges of [false,true])test(`cache eviction cannot count the same incoming message twice (${badges?'native ordinals':'positions only'})`,async t=>{
 const setup=`<script>
  fakeFeishu.render('alpha',0,1000);
  ${badges?`document.querySelectorAll('.js-message-item').forEach(n=>n.setAttribute('data-badge-count',1000+Number(n.dataset.position)));`:''}
 </script>`;
 const page=await fixture(t,html+setup),r=root(page);
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=500);await page.waitForTimeout(70);
 const before=await position(page);
 await page.evaluate(badges=>{
  fakeFeishu.append(1000);
  if(badges)document.querySelector('#alpha-1000').setAttribute('data-badge-count','2000');
 },badges);await page.waitForTimeout(200);
 assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓');
 assert.equal(await r.locator('.message').count(),1000);
 assert.equal(await r.locator('[data-message-id="alpha-1000"]').count(),0,'the newest message was evicted to keep the historical reading window');
 for(let i=0;i<3;i++){
  await page.evaluate(()=>__happyuAgentReading.requestRefresh());await settled(page);
  assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓');
 }
 await page.evaluate(badges=>{
  fakeFeishu.append(1001);
  if(badges)document.querySelector('#alpha-1001').setAttribute('data-badge-count','2001');
 },badges);await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'2 条新消息 ↓');
 await page.evaluate(()=>__happyuAgentReading.requestRefresh());await settled(page);
 assert.equal(await r.locator('.latest').textContent(),'2 条新消息 ↓');
 const after=await position(page);
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
});

test('native unread boundary is shown at its message and survives source virtualization',async t=>{
 const setup=`<script>
  document.querySelectorAll('.js-message-item').forEach(n=>n.classList.add('message-me-read'));
  document.querySelector('#alpha-20').classList.add('show-new-message-hint');
  document.querySelector('#alpha-20').insertAdjacentHTML('afterbegin','<div class="hint-content-box"><div class="hint-content">新消息</div></div>');
 </script>`;
 const page=await fixture(t,html+setup),r=root(page);
 assert.equal(await r.locator('.unread-divider').count(),1);
 assert.equal(await r.locator('[data-message-id="alpha-20"] .unread-divider').textContent(),'以下为新消息');
 assert.equal(await r.locator('.message').count(),20);
 assert.equal((await position(page)).id,'alpha-20');
 assert.equal(await r.locator('.latest').textContent(),'2 条新消息 ↓');
 await page.evaluate(()=>fakeFeishu.render('alpha',23,30));await page.waitForTimeout(180);
 assert.equal(await r.locator('[data-message-id="alpha-20"] .unread-divider').count(),1);
 await page.evaluate(()=>document.querySelector('#alpha-25').classList.add('show-new-message-hint'));await page.waitForTimeout(180);
 assert.equal(await r.locator('.unread-divider').count(),1);
 assert.equal(await r.locator('[data-message-id="alpha-25"] .unread-divider').count(),1);
 await page.evaluate(()=>document.querySelector('#alpha-25').classList.remove('show-new-message-hint'));await page.waitForTimeout(180);
 assert.equal(await r.locator('.unread-divider').count(),0);
});

test('native bottom unread totals take precedence, do not double count hydration, and can be acknowledged',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{
  __happyuAgentReading.viewport.scrollTop=500;
  document.querySelector('.messageList').insertAdjacentHTML('afterend',
   '<div class="messageTip__countTip--top">200 条消息</div>'
   +'<div class="messageTip__countTip--bottom messageTip__countTip--fadeOut">99 条新消息</div>'
   +'<div id="new-tip" class="messageTip__countTip--bottom"><span class="messageTip__countTipText">7 条新消息</span></div>');
  fakeFeishu.append(30);
 });
 await page.waitForTimeout(200);
 assert.equal(await r.locator('.latest').textContent(),'7 条新消息 ↓');
 await page.evaluate(()=>fakeFeishu.append(31));await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'7 条新消息 ↓','native total already includes newly mounted rows');
 await page.evaluate(()=>document.querySelector('#new-tip span').textContent='9 条新消息');await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'9 条新消息 ↓');
 await r.locator('.latest').click();await settled(page);
 await page.evaluate(()=>{__happyuAgentReading.viewport.scrollTop=500;__happyuAgentReading.requestRefresh();});await settled(page);
 assert.equal(await r.locator('.latest').textContent(),'回到最新消息','stale native count cannot resurrect acknowledged messages');
 await page.evaluate(()=>document.querySelector('#new-tip span').textContent='10 条新消息');await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'10 条新消息 ↓');
});

test('native message ordinals count incoming gaps without counting older history or edits',async t=>{
 const setup=`<script>document.querySelectorAll('.js-message-item').forEach(n=>n.setAttribute('data-badge-count',1000+Number(n.dataset.position)));</script>`;
 const page=await fixture(t,html+setup),r=root(page);
 await page.evaluate(()=>{
  __happyuAgentReading.viewport.scrollTop=500;
  fakeFeishu.append(33);document.querySelector('#alpha-33').setAttribute('data-badge-count','1033');
 });await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'4 条新消息 ↓');
 await page.evaluate(()=>{
  document.querySelector('.list_items').insertAdjacentHTML('afterbegin',fakeFeishu.message('alpha',9));
  document.querySelector('#alpha-12 .message-content p').textContent='编辑已有消息';
 });await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'4 条新消息 ↓');
});

test('feed unread counts work before message hydration and capped counts retain their meaning',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{
  __happyuAgentReading.viewport.scrollTop=500;
  document.querySelector('.feed-preview').textContent='新消息预览';
  document.querySelector('.ud__badge__badge__content').textContent='12';
 });await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'12 条新消息 ↓');
 await page.evaluate(()=>__happyuAgentReading.requestRefresh());await settled(page);
 assert.equal(await r.locator('.latest').textContent(),'12 条新消息 ↓');
 await page.evaluate(()=>{fakeFeishu.append(30);fakeFeishu.append(31);});await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'12 条新消息 ↓','hydrating messages already covered by the badge cannot double count');
 await page.evaluate(()=>document.querySelector('.ud__badge__badge__content').textContent='99+');await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'至少 99 条新消息 ↓');
});

test('unknown native totals show a numeric lower bound rather than inventing an exact total',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{
  __happyuAgentReading.viewport.scrollTop=500;
  document.querySelector('.ud__badge__badge__content').textContent='';
  document.querySelector('.feed-preview').textContent='尚未挂载的新消息';
 });await page.waitForTimeout(180);
 assert.equal(await r.locator('.latest').textContent(),'至少 1 条新消息 ↓');
});

test('latest control floats at the bottom without a bar, leaving the last message clear in a narrow viewport',async t=>{
 const page=await fixture(t),r=root(page);
 await page.setViewportSize({width:340,height:400});
 assert.equal(await r.locator('.message-area > .latest').count(),1);
 assert.equal(await r.locator('.footer').isVisible(),false);
 await r.locator('.latest').click();await settled(page);
 const bounds=await page.evaluate(()=>{
  const s=__happyuAgentReading,shadow=s.host.shadowRoot;
  return {last:s.content.lastElementChild.getBoundingClientRect().bottom,
   viewport:s.viewport.getBoundingClientRect().bottom,toolbar:shadow.querySelector('.toolbar').getBoundingClientRect().bottom,
   button:shadow.querySelector('.latest').getBoundingClientRect().toJSON(),
   area:shadow.querySelector('.message-area').getBoundingClientRect().toJSON(),
   top:s.viewport.getBoundingClientRect().top,height:innerHeight};
 });
 assert.ok(bounds.last<=bounds.viewport&&bounds.viewport<=bounds.height);
 assert.ok(bounds.top>=bounds.toolbar);
 assert.ok(bounds.last<bounds.button.top,'the last message remains above the floating button');
 assert.ok(bounds.button.bottom<=bounds.area.bottom&&bounds.button.bottom>bounds.area.bottom-20);
 assert.ok(bounds.button.width<bounds.area.width-36,'only the small button paints over the viewport');
 assert.equal(bounds.viewport,bounds.area.bottom,'there is no full-width reserved button bar');
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=500);await page.waitForTimeout(60);
 const before=await position(page);
 await page.evaluate(()=>{
  document.querySelector('.messageList').insertAdjacentHTML('afterend','<div class="messageTip__countTip--bottom">1,234 条新消息</div>');
 });await page.waitForTimeout(180);
 const after=await position(page);
 assert.equal(await r.locator('.latest').textContent(),'1234 条新消息 ↓');
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 await r.locator('.latest').click();await settled(page);
 await page.evaluate(()=>__happyuAgentReading.status.textContent='暂未收到更早消息，请重试。');
 const unobstructed=await page.evaluate(()=>{
  const s=__happyuAgentReading,shadow=s.host.shadowRoot,button=shadow.querySelector('.latest').getBoundingClientRect();
  s.viewport.scrollTop=s.viewport.scrollHeight;
  return s.content.lastElementChild.getBoundingClientRect().bottom<button.top
   &&button.bottom<shadow.querySelector('.footer').getBoundingClientRect().top;
 });
 assert.ok(unobstructed,'exception status and the latest control cannot cover the final message');
});

test('quoted replies show the relationship and locate a unique cached original without source message actions',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>document.querySelector('.list_items').insertAdjacentHTML('beforeend',fakeFeishu.message('alpha',30,
  '<div class="message-header reply-header"><div class="referencePreviewTitle__name">成员甲</div>'
  +'<div class="referencePreviewTitle__message">alpha 消息 12</div></div>')));
 await r.locator('.quote').waitFor();
 assert.match(await r.locator('.quote').textContent(),/回复 成员甲.*alpha 消息 12/s);
 await r.locator('.quote').click();
 assert.ok(await page.evaluate(()=>{const s=__happyuAgentReading,n=s.content.querySelector('[data-message-id="alpha-12"]');
  return Math.abs(n.getBoundingClientRect().top-s.viewport.getBoundingClientRect().top-12)<2;}));
 assert.equal(await page.evaluate(()=>fakeFeishu.sends),0);
});

test('reading position survives toggling the mode, stores no message text, and disposal restores focus/inert/scroll',async t=>{
 const page=await fixture(t);
 await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop=700);await page.waitForTimeout(80);
 const before=await position(page);
 await page.evaluate(()=>__happyuAgentReading.dispose());
 assert.equal(await page.evaluate(()=>document.body.hasAttribute('inert')),false);
 const saved=await page.evaluate(()=>sessionStorage.getItem('happyu.feishu.reading-position.v1'));
 assert.match(saved,/alpha-/);assert.ok(!saved.includes('消息'));assert.ok(!saved.includes('成员'));
 await enable(page);const after=await position(page);
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 await page.evaluate(()=>document.querySelector('#send').focus());
 assert.equal(await page.evaluate(()=>document.activeElement.id),'happyu-agent-reading');
});

test('missing history gives a retryable error without blocking later messages',async t=>{
 const page=await fixture(t),r=root(page);await page.clock.install();
 await r.locator('.history').click();assert.equal(await r.locator('.history').isDisabled(),true);
 await page.clock.runFor(8500);
 assert.equal(await r.locator('.history').isDisabled(),false);assert.match(await r.locator('.status').textContent(),/暂未收到更早消息/);
 await page.evaluate(()=>fakeFeishu.append(30));await page.clock.runFor(300);
 assert.equal(await r.locator('.message').count(),21);
});

test('ordinary web pages keep their existing reading adapter and Feishu reinjection only updates theme',async t=>{
 const page=await fixture(t);const original=await page.evaluate(()=>{window.oldState=__happyuAgentReading;return __happyuAgentReading.content.children.length;});
 await enable(page);await settled(page);
 assert.equal(await page.evaluate(()=>oldState===__happyuAgentReading),true);
 assert.equal(await root(page).locator('.message').count(),original);
 const other=await fixture(t,'<main><h1>普通文章</h1><p>普通正文。</p></main>');
 await other.waitForFunction(()=>__happyuAgentReading&&!__happyuAgentReading.cursor&&!__happyuAgentReading.needsRefresh);
 assert.equal(await other.evaluate(()=>Boolean(__happyuAgentReading.feishu)),false);
 assert.match(await root(other).locator('.content').textContent(),/普通正文/);
});

test('the messenger can mount after the generic reader has already been injected',async t=>{
 const page=await fixture(t,'<main>加载中</main>');
 await page.evaluate(html=>{
  const template=document.createElement('template');template.innerHTML=html;
  document.body.replaceChildren(template.content.cloneNode(true));
  // Scripts inserted via a template are intentionally run explicitly in this synthetic SPA.
  (0,eval)(document.querySelector('script').textContent);
 },html);
 await page.waitForFunction(()=>__happyuAgentReading?.feishu&&__happyuAgentReading.content.children.length===20);
 assert.equal(await root(page).getByRole('combobox').locator('option').count(),2);
 assert.equal(await page.evaluate(()=>document.querySelectorAll('#happyu-agent-reading').length),1);
});

test('a previously loaded conversation can be restored after its native feed row is virtualized away',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{
  const node=document.querySelector('[data-feed-id="beta"]');node.remove();
  document.querySelector('.feed-main-list').addEventListener('scroll',()=>setTimeout(()=>document.querySelector('.feed-main-list').append(node),60),{once:true});
 });
 await page.waitForTimeout(180);
 await r.getByRole('combobox').selectOption('beta');
 await page.waitForFunction(()=>__happyuAgentReading.context==='beta'&&!__happyuAgentReading.pendingSwitch);
 assert.equal(await r.locator('.message').count(),20);
 assert.ok(!(await r.locator('.content').textContent()).includes('alpha 消息'));
});

test('edited messages refresh in place while unchanged message cards are reused',async t=>{
 const page=await fixture(t);
 await page.evaluate(()=>{
  window.unchanged=__happyuAgentReading.content.children[0];
  document.querySelector('#alpha-12 .message-content p').textContent='已编辑的消息';
 });
 await root(page).getByText('已编辑的消息',{exact:true}).waitFor();
 assert.equal(await page.evaluate(()=>unchanged===__happyuAgentReading.content.children[0]),true);
 assert.equal(await root(page).locator('.message').count(),20);
});

test('late history clears only its own timeout message when earlier messages finally arrive',async t=>{
 const page=await fixture(t),r=root(page);await page.clock.install();
 await r.locator('.history').click();await page.clock.runFor(8500);
 assert.match(await r.locator('.status').textContent(),/暂未收到更早消息/);
 await page.evaluate(()=>document.querySelector('.list_items').insertAdjacentHTML('afterbegin',fakeFeishu.message('alpha',9)));
 await page.clock.runFor(250);
 assert.equal(await r.locator('.status').textContent(),'');
});

test('message image cards load on demand with serialized permissions, zoom and close cleanup',async t=>{
 const page=await fixture(t),r=root(page);let requests=0;
 await page.route('https://team.feishu.cn/message-image.png',route=>{requests++;return route.fulfill({contentType:'image/svg+xml',
  body:'<svg xmlns="http://www.w3.org/2000/svg" width="300" height="200"><rect width="300" height="200" fill="blue"/></svg>'});});
 await page.evaluate(()=>{
  window.imagePermissions=[];__happyuAgentReading.previewBridge=url=>{imagePermissions.push(url);return Promise.resolve();};
  document.querySelector('#alpha-29 .message-content').insertAdjacentHTML('beforeend',
   '<img data-src="https://team.feishu.cn/message-image.png" alt="附件图片">');
 });
 await r.locator('.image-card').waitFor();assert.equal(requests,0);
 await r.locator('.image-card').click();await r.locator('dialog img').evaluate(img=>img.decode());
 assert.equal(requests,1);
 await r.getByRole('button',{name:'放大图片',exact:true}).click();
 assert.equal(await r.locator('dialog output').textContent(),'125%');
 await r.getByRole('button',{name:'关闭 · Esc',exact:true}).click();
 assert.equal(await r.locator('dialog').count(),0);
 assert.deepEqual(await page.evaluate(()=>imagePermissions),['https://team.feishu.cn/message-image.png','']);
});

test('a delayed data-src invalidates its message snapshot and enables image preview without manual refresh',async t=>{
 const page=await fixture(t),r=root(page);let requests=0;
 await page.route('https://team.feishu.cn/delayed.svg',route=>{requests++;return route.fulfill({contentType:'image/svg+xml',
  body:'<svg xmlns="http://www.w3.org/2000/svg" width="300" height="200"><rect width="300" height="200" fill="blue"/></svg>'});});
 await page.evaluate(()=>{
  window.unchangedMessage=__happyuAgentReading.content.firstElementChild;
  document.querySelector('#alpha-29 .message-content').insertAdjacentHTML('beforeend','<img id="delayed-image" alt="延迟图片">');
 });
 await r.locator('.image-card').waitFor();assert.equal(await r.locator('.image-card').isDisabled(),true);
 await page.evaluate(()=>document.querySelector('#delayed-image').setAttribute('data-src','https://team.feishu.cn/delayed.svg'));
 await page.waitForFunction(()=>!__happyuAgentReading.host.shadowRoot.querySelector('.image-card').disabled,{},{timeout:2000});
 assert.equal(requests,0,'image remains lazy until the preview is opened');
 assert.equal(await page.evaluate(()=>unchangedMessage===__happyuAgentReading.content.firstElementChild),true);
 await r.locator('.image-card').click();await r.locator('dialog img').evaluate(img=>img.decode());
 assert.equal(requests,1);
 assert.equal(await r.locator('dialog img').getAttribute('src'),'https://team.feishu.cn/delayed.svg');
});

test('Feishu uses the full shared preview: wheel anchor, dragging, fit, actual size, shortcuts and viewport resizing',async t=>{
 const page=await fixture(t),r=root(page);
 await page.route('https://team.feishu.cn/zoom.svg',route=>route.fulfill({contentType:'image/svg+xml',
  body:'<svg xmlns="http://www.w3.org/2000/svg" width="1600" height="1000"><rect width="1600" height="1000" fill="blue"/></svg>'}));
 await page.evaluate(()=>{
  document.querySelector('#alpha-29 .message-content').insertAdjacentHTML('beforeend','<img data-src="https://team.feishu.cn/zoom.svg" alt="缩放测试">');
 });
 await r.locator('.image-card').click();
 const dialog=r.getByRole('dialog'),stage=dialog.locator('.image-preview-stage'),image=dialog.locator('img');
 await image.waitFor({state:'visible'});
 const readingTop=await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop),bounds=await dialog.boundingBox();
 const fitted=await dialog.locator('output').textContent();
 await dialog.getByRole('button',{name:'原始大小',exact:true}).click();
 assert.equal(await dialog.locator('output').textContent(),'100%');
 assert.equal(Math.round((await image.boundingBox()).width),1600);
 await dialog.getByRole('button',{name:'放大图片',exact:true}).click();
 assert.equal(await dialog.locator('output').textContent(),'125%');
 assert.equal((await dialog.boundingBox()).height,bounds.height);
 const box=await stage.boundingBox(),point={x:box.x+box.width/2+30,y:box.y+box.height/2+20};
 const before=await image.boundingBox(),anchor={x:(point.x-before.x)/before.width,y:(point.y-before.y)/before.height};
 await page.mouse.move(point.x,point.y);await page.mouse.wheel(0,-200);
 await page.waitForFunction(()=>__happyuAgentReading.preview.zoom>1.5);
 const after=await image.boundingBox();
 assert.ok(Math.abs(after.x+anchor.x*after.width-point.x)<2);
 assert.ok(Math.abs(after.y+anchor.y*after.height-point.y)<2);
 const scrollBefore=await stage.evaluate(n=>({x:n.scrollLeft,y:n.scrollTop}));
 await page.mouse.down();await page.mouse.move(point.x-80,point.y-50,{steps:5});await page.mouse.up();
 const scrollAfter=await stage.evaluate(n=>({x:n.scrollLeft,y:n.scrollTop,dragging:n.classList.contains('dragging')}));
 assert.ok(scrollAfter.x>=scrollBefore.x+78);assert.ok(scrollAfter.y>=scrollBefore.y+48);assert.equal(scrollAfter.dragging,false);
 await page.keyboard.press('1');assert.equal(await dialog.locator('output').textContent(),'100%');
 await page.keyboard.press('-');assert.equal(await dialog.locator('output').textContent(),'80%');
 await page.keyboard.press('0');assert.equal(await dialog.locator('output').textContent(),fitted);
 assert.deepEqual(await stage.evaluate(n=>[n.scrollLeft,n.scrollTop]),[0,0]);
 await page.keyboard.press('Escape');assert.equal(await dialog.count(),0);
 assert.equal(await page.evaluate(()=>__happyuAgentReading.viewport.scrollTop),readingTop);
 assert.equal(await page.evaluate(()=>fakeFeishu.historyRequests),0);
 await r.locator('.image-card').click();await image.waitFor({state:'visible'});
 await page.setViewportSize({width:340,height:500});
 await page.waitForFunction(()=>{
  const p=__happyuAgentReading.preview,rect=p.image.getBoundingClientRect(),stage=p.image.closest('.image-preview-stage').getBoundingClientRect();
  return p.fitted&&p.dialog.getBoundingClientRect().width<340&&rect.width<=stage.width-30&&rect.height<=stage.height-30;
 });
 await page.evaluate(()=>__happyuAgentReading.dispose());
 assert.equal(await r.count(),0);assert.equal(await page.evaluate(()=>document.body.inert),false);
});

test('disposing Feishu while image authorization is pending prevents late loading and revokes permission',async t=>{
 const page=await fixture(t),r=root(page);let requests=0;
 await page.route('https://team.feishu.cn/pending.svg',route=>{requests++;return route.abort();});
 await page.evaluate(()=>{
  window.permissions=[];
  __happyuAgentReading.previewBridge=url=>{permissions.push(url);return url?new Promise(resolve=>window.releaseImage=resolve):Promise.resolve();};
  document.querySelector('#alpha-29 .message-content').insertAdjacentHTML('beforeend','<img data-src="https://team.feishu.cn/pending.svg">');
 });
 await r.locator('.image-card').click();await page.waitForFunction(()=>Boolean(window.releaseImage));
 await page.evaluate(()=>{__happyuAgentReading.dispose();releaseImage();});
 await page.waitForFunction(()=>permissions.at(-1)==='');
 assert.equal(requests,0);assert.equal(await r.count(),0);
});

test('the shared preview preserves Feishu support for same-origin blob images',async t=>{
 const page=await fixture(t),r=root(page);
 await page.evaluate(()=>{
  const url=URL.createObjectURL(new Blob(['<svg xmlns="http://www.w3.org/2000/svg" width="300" height="200"><rect width="300" height="200" fill="blue"/></svg>'],{type:'image/svg+xml'}));
  window.blobImage=url;window.permissions=[];__happyuAgentReading.previewBridge=url=>{permissions.push(url);return Promise.resolve();};
  const img=document.createElement('img');img.dataset.src=url;document.querySelector('#alpha-29 .message-content').append(img);
 });
 await r.locator('.image-card').click();await r.locator('dialog img').waitFor({state:'visible'});
 assert.equal(await r.locator('dialog img').evaluate(img=>img.naturalWidth),300);
 await r.getByRole('button',{name:'放大图片',exact:true}).click();assert.equal(await r.locator('dialog output').textContent(),'125%');
 await page.keyboard.press('Escape');await page.waitForFunction(()=>permissions.length===2);
 assert.deepEqual(await page.evaluate(()=>permissions),['','']);
 await page.evaluate(()=>URL.revokeObjectURL(blobImage));
});
