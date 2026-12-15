const {test,before,after}=require('node:test');
const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {join}=require('node:path');
const {chromium}=require('playwright');
const script=readFileSync(join(__dirname,'../../main/resources/scripts/qq-messages.js'),'utf8');
const preview=readFileSync(join(__dirname,'../../main/resources/scripts/image-preview.js'),'utf8');
const theme={bg:'#202124',fg:'#d4d4d4',muted:'#92979e',link:'#6ca8ff',border:'#414347',card:'#292b30'};
const message=(i,extra={})=>({id:'m'+i,time:1700000000+i,senderId:i%3===0?'1000':'2000',author:i%3===0?'Me':'Friend',self:i%3===0,
 segments:[{type:'text',text:'message '+i+'\nA message long enough to test scroll anchoring.'}],text:'message '+i,arrival:0,...extra});
const model=()=>({account:'1000',accountName:'Me',connected:true,active:true,status:'已连接 · Me · 只读',selected:'p:2000',theme,
 conversations:[{key:'p:2000',name:'Friend',group:false,unread:0},{key:'g:3000',name:'Group',group:true,unread:0}],
 messages:Array.from({length:20},(_,i)=>message(i)),revision:0,initialized:false,loading:false,error:'',exhausted:false,lastArrival:0,sequence:1});
let browser;
before(async()=>{browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_EXECUTABLE});});
after(async()=>{await browser?.close();});
async function push(page,changes={}){await page.evaluate(changes=>{Object.assign(qqModel,changes);qqModel.sequence++;__happyuQq.update({...qqModel});},changes);}
async function fixture(t,initial=model(),finish=true){
 const page=await browser.newPage({viewport:{width:538,height:760}});t.after(()=>page.close());
 page.setDefaultTimeout(5000);
 await page.route('https://happyu.test/qq/',route=>route.fulfill({contentType:'text/html; charset=utf-8',body:'<!doctype html><body></body>'}));
 await page.goto('https://happyu.test/qq/');
 await page.evaluate(({script,preview,initial})=>{
  window.qqRequests=[];window.qqModel=initial;
  (0,eval)(script)(request=>{qqRequests.push(request);return Promise.resolve('');},(0,eval)(preview));
  __happyuQq.update({...qqModel});
 },{script,preview,initial});
 if(finish){await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'));await push(page,{initialized:true,revision:1});}
 await page.waitForTimeout(50);await page.evaluate(()=>qqRequests.length=0);return page;
}
const root=page=>page.locator('#happyu-qq');
const anchor=page=>page.evaluate(()=>{const s=__happyuQq,top=s.viewport.getBoundingClientRect().top;
 const n=[...s.content.children].find(n=>n.getBoundingClientRect().bottom>top+2);
 return {id:n?.dataset.messageId,offset:n?.getBoundingClientRect().top-top,top:s.viewport.scrollTop};});
async function historical(page){await page.evaluate(()=>__happyuQq.viewport.scrollTop=500);await page.waitForTimeout(60);}

test('QQ renders an Agent message-only view and treats message HTML as text',async t=>{
 const initial=model();initial.messages[0]=message(0,{segments:[{type:'text',text:'<img src=x onerror=alert(1)> https://example.com/page'}]});
 initial.messages[18].replyId='m3';initial.messages[19].id='90071992547409931234';
 const page=await fixture(t,initial),r=root(page);
 assert.equal(await r.locator('.message').count(),20);assert.ok(await r.locator('.self').count()>0);
 assert.equal(await r.locator('.body img').count(),0);assert.match(await r.locator('.body').first().textContent(),/<img src=x/);
 assert.equal(await r.locator('.message').last().getAttribute('data-message-id'),'90071992547409931234');
 assert.match(await r.locator('.quote').textContent(),/回复 Me.*message 3/s);
 assert.equal(await r.locator('textarea,[contenteditable=true]').count(),0);
 await r.locator('.body a').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='open'));
 assert.equal(await page.evaluate(()=>qqRequests.find(r=>r.action==='open').url),'https://example.com/page');
});

test('switching conversations retains each reader anchor and the searchable conversation list',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);const before=await anchor(page);
 await r.getByRole('button',{name:'会话',exact:true}).click();await r.getByRole('searchbox').fill('Group');
 assert.equal(await r.locator('.conversations button').count(),1);await r.locator('.conversations button').click();
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='select'&&r.key==='g:3000'));
 const group=Array.from({length:20},(_,i)=>message(i,{id:'g'+i,author:'Member'}));
 await push(page,{selected:'g:3000',messages:group,revision:0});await push(page,{revision:1});
 await r.locator('select').selectOption('p:2000');
 await push(page,{selected:'p:2000',messages:model().messages,revision:1});await push(page,{revision:2});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
});

test('new messages preserve history; latest waits for the actual API completion even with unchanged IDs',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);const before=await anchor(page);
 await push(page,{messages:[...model().messages,message(20,{arrival:1})],lastArrival:1,
  conversations:[{key:'p:2000',name:'Friend',group:false,unread:1},{key:'g:3000',name:'Group',group:true,unread:0}]});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await r.locator('.latest').textContent(),'1 条新消息 ↓');
 await r.locator('.latest').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='latest'));
 await push(page,{loading:true,loadKind:'latest'});await push(page,{loading:false});
 assert.equal(await r.locator('.latest').isDisabled(),true);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 await push(page,{revision:2,loading:false,loadKind:'latest'});
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='ack'&&r.through===1));
 assert.ok(await page.evaluate(()=>{const v=__happyuQq.viewport;return v.scrollHeight-v.clientHeight-v.scrollTop<2;}));
 assert.equal(await r.locator('.latest').isDisabled(),false);
});

test('failed latest requests preserve unread and release the control for retry',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);
 const conversations=model().conversations;conversations[0].unread=2;
 await push(page,{conversations,lastArrival:2});await page.evaluate(()=>qqRequests.length=0);
 await r.locator('.latest').click();await page.waitForFunction(()=>__happyuQq.latestPending);
 await push(page,{loading:false,loadKind:'latest',revision:2,error:'消息未加载成功，请重试。'});
 assert.equal(await r.locator('.latest').isDisabled(),false);assert.match(await r.locator('.status,.footer').textContent(),/重试/);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 await r.locator('.latest').click();await page.waitForFunction(()=>__happyuQq.latestPending);
 await push(page,{revision:3,error:''});await page.waitForFunction(()=>qqRequests.some(r=>r.action==='ack'));
});

test('prepending history preserves the visible anchor and reuses unchanged message nodes',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);const before=await anchor(page);
 await page.evaluate(()=>window.keptQqNode=__happyuQq.cards.get('m15').node);
 await r.locator('.history').evaluate(button=>button.click());await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='earlier'));
 await push(page,{messages:[...Array.from({length:10},(_,i)=>message(i-10)),...model().messages],revision:2,loadKind:'earlier'});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await page.evaluate(()=>keptQqNode===__happyuQq.cards.get('m15').node),true);
});

test('a failed latest request at the old bottom cannot acknowledge messages received during the request',async t=>{
 const page=await fixture(t),r=root(page);await r.locator('.latest').click();await page.waitForFunction(()=>__happyuQq.latestPending);
 const conversations=model().conversations;conversations[0].unread=1;
 await push(page,{messages:[...model().messages,message(20,{arrival:1})],conversations,lastArrival:1,loading:true,loadKind:'latest'});
 await push(page,{loading:false,revision:2,error:'请求超时，可重试。'});
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 assert.equal(await r.locator('.latest').isDisabled(),false);
});

test('scrolling upward while latest is pending cancels following and keeps the historical anchor on return',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);
 await r.locator('.latest').click();await page.waitForFunction(()=>__happyuQq.latestPending);
 await r.locator('.viewport').evaluate(node=>node.dispatchEvent(new WheelEvent('wheel',{deltaY:-20,bubbles:true})));
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='cancelLatest'));
 const before=await anchor(page);await push(page,{messages:[...model().messages,message(20,{arrival:1})],revision:2,loadKind:'latest',lastArrival:1});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
});

test('a saved older anchor is restored by fetching larger history windows without overwriting it',async t=>{
 const initial=model();initial.position={id:'m-5',offset:12,top:320,bottom:false};
 const page=await fixture(t,initial,false);
 await push(page,{initialized:true,revision:1});await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='earlier'));
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='position').length),0);
 await push(page,{messages:[...Array.from({length:10},(_,i)=>message(i-10)),...model().messages],revision:2,loadKind:'earlier'});
 const after=await anchor(page);assert.equal(after.id,'m-5');assert.ok(Math.abs(after.offset-12)<2);
});

test('hidden and inactive views never acknowledge incoming messages',async t=>{
 const page=await fixture(t);await push(page,{active:false,messages:[...model().messages,message(20,{arrival:1})],lastArrival:1,
  conversations:[{key:'p:2000',name:'Friend',group:false,unread:1}]});
 await page.waitForTimeout(80);assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 await push(page,{active:true});await page.waitForFunction(()=>qqRequests.some(r=>r.action==='ack'&&r.through===1));
});

test('image cards load only when opened and use the shared zoom preview',async t=>{
 const initial=model();initial.messages[19]=message(19,{segments:[{type:'image',name:'photo',url:'https://images.test/photo.svg',file:'photo'}]});
 const page=await fixture(t,initial),r=root(page);let images=0;
 await page.route('https://images.test/photo.svg',route=>{images++;return route.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="900"><rect width="1200" height="900" fill="blue"/></svg>'});});
 assert.equal(images,0);await r.locator('.image-card').click();await r.locator('.image-preview img').waitFor({state:'visible'});
 assert.equal(images,1);await r.getByRole('button',{name:'放大图片',exact:true}).click();
 assert.match(await r.locator('.image-preview output').textContent(),/%/);
 await page.keyboard.press('Escape');assert.equal(await r.locator('.image-preview').count(),0);
 assert.ok(await page.evaluate(()=>qqRequests.some(r=>r.action==='preview'&&r.url==='')));
});

test('a late image address cannot open a preview after switching conversations',async t=>{
 const initial=model();initial.messages[19]=message(19,{segments:[{type:'image',name:'photo',url:'',file:'photo'}]});
 const page=await fixture(t,initial),r=root(page);await r.locator('.image-card').click();
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='image'));
 await push(page,{selected:'g:3000',messages:[message(1,{id:'g1'})],revision:0});
 await push(page,{revision:1});assert.equal(await r.locator('.image-preview').count(),0);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='preview').length),0);
});

test('late image resolution opens the right shared preview and errors are retryable',async t=>{
 const initial=model();initial.messages[19]=message(19,{segments:[{type:'image',name:'photo',url:'',file:'photo'}]});
 const page=await fixture(t,initial),r=root(page);await r.locator('.image-card').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='image'));
 let rows=model().messages;rows[19]=message(19,{segments:[{type:'image',name:'photo',file:'photo',error:'图片地址不可用'}]});
 await push(page,{messages:rows});assert.match(await r.locator('.footer').textContent(),/图片地址/);assert.equal(await r.locator('.image-card').isDisabled(),false);
 await r.locator('.image-card').click();rows[19].segments[0]={type:'image',name:'photo',file:'photo',url:'https://images.test/photo.svg'};
 await page.route('https://images.test/photo.svg',route=>route.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="50" height="50"/>'}));
 await push(page,{messages:rows});await r.locator('.image-preview img').waitFor({state:'visible'});
});

test('reply links locate cached originals and remain in history when new messages arrive',async t=>{
 const initial=model();initial.messages[19].replyId='m3';const page=await fixture(t,initial),r=root(page);
 await r.locator('.quote').click();const before=await anchor(page);assert.equal(before.id,'m3');
 await push(page,{messages:[...initial.messages,message(20,{arrival:1})],lastArrival:1});const after=await anchor(page);
 assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
});

test('failed quoted-message lookups can be retried',async t=>{
 const initial=model();initial.messages[19].replyId='missing';const page=await fixture(t,initial),r=root(page);
 await r.locator('.quote').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='reply'));
 await push(page,{error:'引用的消息尚不可用，可稍后重试。'});
 assert.equal(await r.locator('.quote').isDisabled(),false);
});

test('an evicted quote target releases its button and an interrupted retry also releases it',async t=>{
 const initial=model();initial.messages[19].replyId='missing';const page=await fixture(t,initial),r=root(page);
 await r.locator('.quote').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='reply'));
 assert.equal(await r.locator('.quote').isDisabled(),true);
 await push(page,{error:'引用的消息超出当前缓存范围，请上滑加载历史后重试。'});
 assert.equal(await r.locator('.quote').isDisabled(),false);assert.match(await r.locator('.footer').textContent(),/缓存/);
 await r.locator('.quote').click();await page.waitForFunction(()=>qqRequests.filter(r=>r.action==='reply').length===2);
 await push(page,{error:''});assert.equal(await r.locator('.quote').isDisabled(),true);
 await push(page,{connected:false});assert.equal(await r.locator('.quote').isDisabled(),false);
 assert.equal(await page.evaluate(()=>__happyuQq.reply),null);
});

test('an interrupted image card becomes retryable after reconnect without opening a stale preview',async t=>{
 const initial=model();initial.messages[19]=message(19,{segments:[{type:'image',name:'photo',url:'',file:'photo'}]});
 const page=await fixture(t,initial),r=root(page);
 await r.locator('.image-card').click();await page.waitForFunction(()=>qqRequests.some(r=>r.action==='image'));
 let rows=initial.messages.map(m=>m.id==='m19'?{...m,segments:[{...m.segments[0],loading:true}]}:m);
 await push(page,{messages:rows});assert.equal(await r.locator('.image-card').isDisabled(),true);
 rows=initial.messages.map(m=>m.id==='m19'?{...m,segments:[{...m.segments[0],loading:false,error:'图片加载已中断，请重试。'}]}:m);
 await push(page,{messages:rows,connected:false});
 assert.equal(await r.locator('.image-card').isDisabled(),false);assert.match(await r.locator('.image-card').getAttribute('title'),/重试/);
 assert.equal(await r.locator('.image-preview').count(),0);
 assert.equal(await page.evaluate(()=>__happyuQq.image),null);
 await push(page,{connected:true});await push(page,{revision:2});
 await r.locator('.image-card').click();await page.waitForFunction(()=>qqRequests.filter(r=>r.action==='image').length===2);
 assert.equal(await r.locator('.image-preview').count(),0);
});

test('stale snapshots are ignored and disposal closes image state and persists the reading anchor',async t=>{
 const page=await fixture(t);await historical(page);
 await page.evaluate(()=>__happyuQq.update({...qqModel,sequence:0,selected:'g:3000',messages:[]}));
 assert.equal(await root(page).locator('.message').count(),20);
 await page.evaluate(()=>__happyuQq.dispose());assert.equal(await root(page).count(),0);
 assert.ok(await page.evaluate(()=>qqRequests.some(r=>r.action==='position'&&r.position.bottom===false)));
});

test('missing historical bodies expose a retry action and recover without non-text placeholders',async t=>{
 const initial=model();
 initial.messages[19]=message(19,{segments:[],text:'',incomplete:true});
 const page=await fixture(t,initial),r=root(page);
 assert.equal(await r.locator('.message-retry').count(),1);
 assert.match(await r.locator('.message-retry').textContent(),/正文尚未加载/);
 assert.doesNotMatch(await r.locator('.body').last().textContent(),/非文本消息/);
 await r.locator('.message-retry').click();
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='message'&&r.id==='m19'&&r.key==='p:2000'&&r.account==='1000'));
 const loading=initial.messages.map(m=>m.id==='m19'?{...m,bodyLoading:true}:m);
 await push(page,{messages:loading});assert.equal(await r.locator('.message-retry').isDisabled(),true);
 await push(page,{messages:initial.messages.map(m=>m.id==='m19'?{...m,bodyError:'正文暂不可用，可稍后重试。'}:m)});
 assert.equal(await r.locator('.message-retry').isDisabled(),false);
 await push(page,{messages:initial.messages.map(m=>m.id==='m19'?message(19,{incomplete:false}):m)});
 assert.equal(await r.locator('.message-retry').count(),0);assert.match(await r.locator('.body').last().textContent(),/message 19/);
});

test('a full history cache remains pageable and only an exhausted native page disables history',async t=>{
 const page=await fixture(t),r=root(page);
 await push(page,{exhausted:false,hasLater:true,maxMessages:5000});
 assert.equal(await r.locator('.history').isDisabled(),false);
 assert.equal(await r.locator('.history').textContent(),'↑ 上滑加载更早消息');
 await r.locator('.history').evaluate(button=>button.click());
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='earlier'));
 const requests=await page.evaluate(()=>qqRequests);
 assert.ok(requests.findIndex(r=>r.action==='position')<requests.findIndex(r=>r.action==='history'));
 await push(page,{revision:2,exhausted:true});
 assert.equal(await r.locator('.history').isDisabled(),true);
 assert.equal(await r.locator('.history').textContent(),'暂未返回更早消息');
});

test('moving a bounded window backwards keeps the visible message in place',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);const before=await anchor(page);
 await r.locator('.history').evaluate(button=>button.click());
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='earlier'));
 await push(page,{messages:Array.from({length:20},(_,i)=>message(i-10)),revision:2,hasLater:true,loadKind:'earlier'});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await r.locator('.message').count(),20);
 assert.equal(await r.locator('.history').isDisabled(),false);
});

test('the historical tail loads later pages without jumping or clearing unread messages',async t=>{
 const page=await fixture(t),r=root(page);await historical(page);
 const conversations=model().conversations;conversations[0].unread=1;
 await push(page,{hasLater:true,conversations,lastArrival:1});
 await r.locator('.viewport').evaluate(node=>node.scrollTop=node.scrollHeight);
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='history'&&r.kind==='later'));
 const before=await anchor(page);
 await r.locator('.viewport').evaluate(node=>node.dispatchEvent(new WheelEvent('wheel',{deltaY:80,bubbles:true})));
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='history'&&r.kind==='later').length),1);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='position').at(-1).position.bottom),false);
 await push(page,{messages:Array.from({length:20},(_,i)=>message(i+10)),revision:2,loadKind:'later'});
 const after=await anchor(page);assert.equal(after.id,before.id);assert.ok(Math.abs(after.offset-before.offset)<2);
 assert.equal(await r.locator('.message').count(),20);
 assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='ack').length),0);
 await r.locator('.latest').click();await page.waitForFunction(()=>__happyuQq.latestPending);
 await push(page,{messages:Array.from({length:20},(_,i)=>message(i+40)),hasLater:false,revision:3,loadKind:'latest'});
 await page.waitForFunction(()=>qqRequests.some(r=>r.action==='ack'));
 assert.ok(await page.evaluate(()=>{const v=__happyuQq.viewport;return v.scrollHeight-v.clientHeight-v.scrollTop<2;}));
});
