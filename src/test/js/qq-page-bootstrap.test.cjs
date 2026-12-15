const {test,before,after}=require('node:test');
const assert=require('node:assert/strict');
const {mkdtempSync,writeFileSync,rmSync}=require('node:fs');
const {tmpdir}=require('node:os');
const {join,resolve}=require('node:path');
const {fileURLToPath}=require('node:url');
const {execFileSync}=require('node:child_process');
const {chromium}=require('playwright');
let browser,directory,fixture;
const javaTool=name=>process.env.JAVA_HOME
  ? join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')) : name;

before(async()=>{
  directory=mkdtempSync(join(tmpdir(),'happyu-qq-bootstrap-'));
  const driver=join(directory,'QqPageFixture.java');
  writeFileSync(driver,`package com.happyu.qq;
    import java.nio.file.Path;
    import java.nio.charset.StandardCharsets;
    import java.util.Base64;
    public final class QqPageFixture {
      public static void main(String[] args) {
        HappyuQqPage page = new HappyuQqPage(Path.of(args[0]));
        String bridge = "request => { window.qqRequests.push(request); return Promise.resolve(''); }";
        for (String value : new String[]{page.url(), page.html(), page.bootstrap(bridge)})
          System.out.println(Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)));
      }
    }`);
  execFileSync(javaTool('javac'),['-encoding','UTF-8','-d',directory,
    resolve(__dirname,'../../main/java/com/happyu/qq/HappyuQqPage.java'),driver]);
  const output=execFileSync(javaTool('java'),['-cp',directory+require('node:path').delimiter+resolve(__dirname,'../../main/resources'),
    'com.happyu.qq.QqPageFixture',directory],{encoding:'utf8'});
  const [url,html,bootstrap]=output.trim().split(/\r?\n/).map(value=>Buffer.from(value,'base64').toString('utf8'));
  fixture={url,html,bootstrap};
  writeFileSync(fileURLToPath(url),html);
  browser=await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_EXECUTABLE});
});
after(async()=>{await browser?.close();if(directory)rmSync(directory,{recursive:true,force:true});});

async function open(t){
  const page=await browser.newPage();t.after(()=>page.close());
  await page.goto(fixture.url);
  await page.evaluate(()=>window.qqRequests=[]);
  return page;
}

test('production QQ file page initializes under its CSP and shows a disconnected interface',async t=>{
  const page=await open(t);
  await page.evaluate(fixture.bootstrap);
  assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='viewReady').length),1);
  assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='viewError').length),0);
  await page.evaluate(()=>__happyuQq.update({account:'',selected:'',connected:false,active:true,sequence:1,
    conversations:[],messages:[],status:'无法连接 QQ；请检查桥接端、地址与令牌。',theme:{bg:'#202124',fg:'#d4d4d4',muted:'#92979e'}}));
  const root=page.locator('#happyu-qq');
  assert.equal(await root.getByText('Agent · QQ',{exact:true}).isVisible(),true);
  assert.equal(await root.getByRole('button',{name:'设置',exact:true}).isVisible(),true);
  assert.match(await root.locator('.connection').textContent(),/无法连接 QQ/);
  await root.getByRole('button',{name:'设置',exact:true}).click();
  await page.waitForFunction(()=>qqRequests.some(r=>r.action==='settings'));
});

test('production bootstrap reports an initialization error instead of falsely reporting ready',async t=>{
  const page=await open(t);
  await page.evaluate(()=>Element.prototype.attachShadow=()=>{throw new Error('simulated startup failure');});
  await page.evaluate(fixture.bootstrap);
  assert.deepEqual(await page.evaluate(()=>qqRequests),[{action:'viewError'}]);
});

test('retrying the production bootstrap replaces the old view and reports readiness again',async t=>{
  const page=await open(t);
  await page.evaluate(fixture.bootstrap);
  await page.evaluate(()=>window.previousQqView=__happyuQq);
  await page.evaluate(fixture.bootstrap);
  assert.equal(await page.locator('#happyu-qq').count(),1);
  assert.equal(await page.evaluate(()=>previousQqView.disposed),true);
  assert.equal(await page.evaluate(()=>qqRequests.filter(r=>r.action==='viewReady').length),2);
});
