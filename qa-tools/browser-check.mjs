import {spawn} from 'node:child_process';
import {writeFileSync, renameSync, mkdirSync, rmSync, existsSync, lstatSync, createReadStream} from 'node:fs';
import {access, mkdtemp, readFile, writeFile, rename, rm, mkdir, realpath, stat, readdir, readlink} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {resolve, join, dirname, extname, sep, basename} from 'node:path';
import {pathToFileURL, fileURLToPath} from 'node:url';
import {createHash, randomUUID} from 'node:crypto';
import {createServer} from 'node:http';
import assert from 'node:assert/strict';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
process.chdir(ROOT);
const mode = process.argv[2];
if (process.argv.length !== 3 || !['--prototype', '--product', '--mobile-product'].includes(mode)) {
  throw new Error('Usage: node qa-tools/browser-check.mjs --prototype|--product');
}
const output = join(ROOT, 'verification', 'browser', new Date().toISOString().replace(/[:.]/g, '-') + '-' + randomUUID());
await mkdir(output, {recursive: true, mode: 0o700});
const delay = ms => new Promise(done => setTimeout(done, ms));
const browserEnv = Object.fromEntries(['PATH','HOME','TMPDIR','TMP','TEMP','LANG','LC_ALL','DISPLAY','XDG_RUNTIME_DIR','SYSTEMROOT'].filter(key => process.env[key]).map(key => [key, process.env[key]]));
let fixtureToken = process.env.MEMO_QA_TOKEN || '';
let desktopSelection;
function redact(value) {
  if (typeof value === 'string') return fixtureToken ? value.split(fixtureToken).join('[REDACTED]') : value;
  if (Array.isArray(value)) return value.map(redact);
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, redact(item)]));
  return value;
}
async function waitFor(action, label, timeout = 45000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    try { const result = await action(); if (result) return result; } catch {}
    await delay(100);
  }
  throw new Error('Timed out: ' + label);
}
async function chromeBundleDigest(app) {
  const rows = [];
  const walk = async (directory, prefix = '') => {
    for (const item of await readdir(directory,{withFileTypes:true})) {
      const relative = prefix + item.name, path = join(directory,item.name);
      if (item.isSymbolicLink()) rows.push(['l',relative,await readlink(path)]);
      else if (item.isDirectory()) { rows.push(['d',relative,'']); await walk(path,relative + '/'); }
      else if (item.isFile()) {
        const hash = createHash('sha256');
        for await (const chunk of createReadStream(path)) hash.update(chunk);
        rows.push(['f',relative,hash.digest('hex')]);
      } else throw new Error('Unsupported Chrome bundle member');
    }
  };
  await walk(app);
  rows.sort((a,b) => Buffer.compare(Buffer.from(a[1]),Buffer.from(b[1])));
  return createHash('sha256').update(JSON.stringify(rows)).digest('hex');
}
async function executable() {
  const names = ['Google Chrome','Google Chrome for Testing','google-chrome','chromium','chromium-browser','chrome.exe'];
  const override = process.env.MEMO_CHROME_BINARY;
  if (override && names.includes(basename(override))) {
    try { await access(override); desktopSelection = {source:'explicit',executable:override}; return override; } catch {}
  }
  const manifest = join(ROOT,'tools','.runtime','chrome-for-testing.json');
  let present = false;
  try { present = Boolean(lstatSync(manifest)); } catch (error) { if (error.code !== 'ENOENT') throw error; }
  if (present) {
    try {
      assert(!lstatSync(manifest).isSymbolicLink());
      const selected = JSON.parse(await readFile(manifest,'utf8'));
      assert(selected.schema_version === 1 && selected.version === '158.0.8127.88' && selected.platform === 'mac-arm64');
      const expected = join(ROOT,'tools','.runtime','chrome-for-testing',selected.version,'contents','chrome-mac-arm64','Google Chrome for Testing.app','Contents','MacOS','Google Chrome for Testing');
      const binary = resolve(ROOT,selected.executable);
      assert(binary === expected && !lstatSync(binary).isSymbolicLink());
      assert((await realpath(binary)).startsWith(join(ROOT,'tools','.runtime','chrome-for-testing') + sep));
      const metadata = await stat(binary);
      assert(metadata.isFile() && (metadata.mode & 0o111));
      assert(createHash('sha256').update(await readFile(binary)).digest('hex') === selected.executable_sha256);
      const app = resolve(ROOT,selected.app);
      assert(app === dirname(dirname(dirname(binary))));
      assert(await chromeBundleDigest(app) === selected.bundle_sha256);
      desktopSelection = {source:'project-local-cft',executable:binary,version:selected.version,as_of:selected.as_of,
        executable_sha256:selected.executable_sha256,bundle_sha256:selected.bundle_sha256,publisher_verified:false};
      return binary;
    } catch { throw new Error('NOT_RUN: project-local Chrome test manifest or executable failed validation; run approved bootstrap'); }
  }
  const candidates = ['/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser'];
  for (const candidate of candidates) {
    try { await access(candidate); desktopSelection = {source:'global',executable:candidate}; return candidate; } catch {}
  }
  throw new Error('NOT_RUN: Chrome/Chromium executable is unavailable');
}
class Browser {
  constructor(label, profile, report) {
    this.label = label; this.profile = profile; this.report = report;
    this.pending = new Map(); this.listeners = new Set(); this.sequence = 0;
    this.databaseWorkers = new Map(); this.workerStarts = new Map();
    this.report.diagnostics ||= [];
    this.exited = false; this.stderr = '';
  }
  async start(endpoint = null) {
    this.mobile = endpoint !== null;
    let port;
    if (typeof WebSocket !== 'function') throw new Error('NOT_RUN: Node 22+ global WebSocket is required');
    if (!this.mobile) {
    // This profile is owned by this run; preserve storage but require this launch's endpoint.
    await rm(join(this.profile, 'DevToolsActivePort'), {force:true});
    const binary = await executable();
    this.executableSelection = desktopSelection;
    this.process = spawn(binary, ['--headless=new','--remote-debugging-port=0','--user-data-dir=' + this.profile,'--no-first-run','--no-default-browser-check','about:blank'], {env: browserEnv, stdio: ['ignore','ignore','pipe']});
    this.process.on('exit', (code, signal) => {
      this.exited = true;
      (this.report.processExits ||= []).push({browser:this.label, code, signal});
    });
    this.process.on('error', error => { this.launchError = error; this.exited = true; });
    this.process.stderr.on('data', data => { this.stderr = (this.stderr + data.toString()).slice(-65536); });
    port = await waitFor(async () => {
      if (this.launchError || this.exited) throw this.launchError || new Error('Chrome exited');
      return (await readFile(join(this.profile, 'DevToolsActivePort'), 'utf8')).trim().split('\n');
    }, 'Chrome startup', 15000);
    }
    this.ws = new WebSocket(endpoint || ('ws://127.0.0.1:' + port[0] + port[1]));
    await new Promise((done, reject) => {
      const timer = setTimeout(() => reject(new Error('CDP connection timeout')), 10000);
      this.ws.addEventListener('open', () => { clearTimeout(timer); done(); }, {once:true});
      this.ws.addEventListener('error', () => { clearTimeout(timer); reject(new Error('CDP connection failed')); }, {once:true});
    });
    this.ws.addEventListener('message', event => {
      const message = JSON.parse(event.data);
      if (message.id) {
        const pending = this.pending.get(message.id);
        if (pending) {
          clearTimeout(pending.timer); this.pending.delete(message.id);
          message.error ? pending.reject(new Error(JSON.stringify(message.error))) : pending.resolve(message.result);
        }
      } else for (const listener of this.listeners) listener(message);
    });
    const observedBrowser = await this.call('Browser.getVersion');
    if (!this.mobile && this.executableSelection?.source === 'project-local-cft') {
      assert.equal(observedBrowser.product.split('/').at(-1),this.executableSelection.version,'Actual Chrome runtime must match the selected test artifact');
    }
    this.report.environments.push({label:this.label,browser:observedBrowser,pid:this.process?.pid,
      executable:this.mobile ? {source:'owned-android-devtools'} : this.executableSelection});
    let targetId;
    if (this.mobile) {
      const {targetInfos} = await this.call('Target.getTargets');
      const pages = targetInfos.filter(target => target.type === 'page');
      if (pages.length !== 1 || pages[0].url !== 'about:blank') {
        throw new Error('NOT_RUN: owned Android Chrome must expose exactly one about:blank page; refusing restored or ambiguous targets');
      }
      targetId = pages[0].targetId;
      this.report.actions.push({browser:this.label,action:'attach-owner-launched-about-blank',targetId});
    } else {
      ({targetId} = await this.call('Target.createTarget', {url:'about:blank'}));
    }
    const {sessionId} = await this.call('Target.attachToTarget', {targetId, flatten:true});
    this.session = sessionId; this.loads = [];
    this.listeners.add(event => {
      if (event.method === 'Target.attachedToTarget' && event.params.targetInfo.type === 'worker') {
        const {sessionId, targetInfo} = event.params;
        this.databaseWorkers.set(sessionId, targetInfo);
        const starting = (async () => {
          try {
            if (!await this.initializeWorker(sessionId)) this.databaseWorkers.delete(sessionId);
          } finally {
            try { await this.call('Runtime.runIfWaitingForDebugger', {}, sessionId); }
            catch (error) { if (this.databaseWorkers.has(sessionId)) throw error; }
          }
        })();
        this.workerStarts.set(sessionId, starting);
        starting.catch(error => {
          if (this.workerStarts.has(sessionId)) this.report.diagnostics.push({browser:this.label, kind:'worker-start-error', error:String(error.message)});
        }).finally(() => this.workerStarts.delete(sessionId));
      }
      if (event.method === 'Target.attachedToTarget' && event.params.targetInfo.type !== 'worker') {
        this.call('Runtime.runIfWaitingForDebugger', {}, event.params.sessionId).catch(error => {
          this.report.diagnostics.push({browser:this.label, kind:'target-resume-error', error:String(error.message)});
        });
      }
      if (event.method === 'Target.detachedFromTarget') {
        this.databaseWorkers.delete(event.params.sessionId); this.workerStarts.delete(event.params.sessionId);
      }
      if (event.sessionId === this.session && event.method === 'Page.lifecycleEvent' && event.params.name === 'load') this.loads.push(event.params.loaderId);
      if (event.sessionId !== this.session) return;
      this.report.diagnostics ||= [];
      if (event.method === 'Page.javascriptDialogOpening' && event.params.type === 'beforeunload' && this.acceptReloadConfirmation) {
        this.report.actions.push({browser:this.label, action:'accept-beforeunload', reason:'explicit page reload; persistence is asserted after navigation'});
        this.page('Page.handleJavaScriptDialog', {accept:true}).catch(error => {
          this.report.diagnostics.push({browser:this.label, kind:'reload-dialog-error', error:String(error.message)});
        });
      }
      if (event.method === 'Runtime.exceptionThrown') {
        const detail = event.params.exceptionDetails;
        this.report.diagnostics.push({browser:this.label, kind:'runtime-exception', description:detail.exception?.description || detail.text});
      }
      if (event.method === 'Runtime.consoleAPICalled' && event.params.type === 'error') {
        this.report.diagnostics.push({browser:this.label, kind:'console-error', arguments:event.params.args.map(item => String(item.value ?? item.description ?? item.type))});
      }
      if (event.method === 'Network.loadingFailed') this.report.diagnostics.push({browser:this.label, kind:'network-error', error:event.params.errorText});
    });
    await this.page('Target.setAutoAttach', {autoAttach:true, waitForDebuggerOnStart:false, flatten:true});
    await this.page('Page.enable');
    await this.page('Page.bringToFront');
    await this.page('Page.setLifecycleEventsEnabled', {enabled:true});
    await this.page('Runtime.enable');
    await this.page('Network.enable');
    await this.page('Accessibility.enable');
    if (!this.mobile) await this.page('Emulation.setDeviceMetricsOverride', {width:1440, height:900, deviceScaleFactor:1, mobile:false});
    else this.viewport = await this.evaluate('({width:innerWidth,height:innerHeight})');
  }
  call(method, params = {}, sessionId) {
    return new Promise((resolve, reject) => {
      const id = ++this.sequence;
      const timer = setTimeout(() => { this.pending.delete(id); reject(new Error('CDP timeout: ' + method)); }, 30000);
      this.pending.set(id, {resolve,reject,timer});
      this.ws.send(JSON.stringify({id,method,params,...(sessionId ? {sessionId} : {})}));
    });
  }
  page(method, params = {}) {
    if (method === 'Emulation.setDeviceMetricsOverride') this.viewport = params;
    return this.call(method, params, this.session);
  }
  async evaluate(expression) {
    const result = await this.page('Runtime.evaluate', {expression, returnByValue:true, awaitPromise:true});
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text || 'Browser evaluation failed');
    return result.result.value;
  }
  async navigate(url) {
    const result = await this.page('Page.navigate', {url});
    if (result.errorText) throw new Error(result.errorText);
    await waitFor(() => this.loads.includes(result.loaderId), 'page load');
    await this.ready();
  }
  async reload() {
    const before = this.loads.length;
    this.acceptReloadConfirmation = true;
    try {
      await this.page('Page.reload', {ignoreCache:false});
      await waitFor(() => this.loads.length > before, 'page reload');
      await this.ready();
    } finally { this.acceptReloadConfirmation = false; }
  }
  async ready() {
    await waitFor(() => this.evaluate("document.readyState === 'complete' && !!document.getElementById('ComposeTarget')"), 'Compose canvas');
    await waitFor(async () => (await this.sql('SELECT singleton FROM sync_meta')).length === 1, 'SQLite schema');
    await delay(250);
    await waitFor(async () => this.mobile ? (await this.textVisible('새 메모') || await this.textVisible('메모 본문')) : this.textVisible('작업공간 연결'), 'font-ready Compose app content');
  }
  async sql(sql, params = []) {
    assert.match(sql, /^\s*SELECT\b/i, 'QA reads must not change app storage');
    const code = (async function(sql, params) {
      return navigator.locks.request('yeobaek.memo.sqlite.v1', {mode:'exclusive'}, () => new Promise((resolve, reject) => {
        const worker = new Worker('sqlite-worker.js');
        const timer = setTimeout(() => { worker.terminate(); reject(new Error('SQLite observation timeout')); }, 10000);
        worker.onmessage = event => {
          if (event.data.id !== 1) return;
          clearTimeout(timer); worker.terminate();
          event.data.error ? reject(new Error('SQLite observation failed')) : resolve(event.data.results.values);
        };
        worker.onerror = () => { clearTimeout(timer); worker.terminate(); reject(new Error('SQLite observation worker failed')); };
        worker.postMessage({id:1, action:'exec', sql, params});
      }));
    }).toString();
    return this.evaluate('(' + code + ')(' + JSON.stringify(sql) + ',' + JSON.stringify(params) + ')');
  }
  async abortNextDurableCommit() {
    await Promise.all([...this.workerStarts].map(([id, starting]) => starting.catch(error => {
      if (this.databaseWorkers.has(id)) throw error;
    })));
    let instrumented = 0;
    for (const sessionId of this.databaseWorkers.keys()) {
      try { if (await this.workerStorageFault(sessionId, true)) instrumented++; }
      catch (error) { if (this.databaseWorkers.has(sessionId)) throw error; }
    }
    assert.ok(instrumented > 0, 'A live owned database worker must receive the actual IDB fault');
    this.report.actions.push({browser:this.label, action:'abort-next-owned-indexeddb-commit'});
  }
  async initializeWorker(sessionId) {
    await this.call('Runtime.enable', {}, sessionId);
    await this.call('Runtime.runIfWaitingForDebugger', {}, sessionId);
    return this.workerStorageFault(sessionId, false);
  }
  async workerStorageFault(sessionId, enabled) {
    const result = await this.call('Runtime.evaluate', {expression:`(() => {
      if (!self.location.pathname.endsWith('/sqlite-worker.js')) return false;
      if (${enabled} && !self.__memoQaOriginalTransaction) {
        const original = IDBDatabase.prototype.transaction;
        self.__memoQaOriginalTransaction = original;
        IDBDatabase.prototype.transaction = function(...args) {
          const transaction = Reflect.apply(original, this, args);
          if (args[1] === 'readwrite') {
            IDBDatabase.prototype.transaction = original;
            delete self.__memoQaOriginalTransaction;
            queueMicrotask(() => transaction.abort());
          }
          return transaction;
        };
      } else if (!${enabled} && self.__memoQaOriginalTransaction) {
        IDBDatabase.prototype.transaction = self.__memoQaOriginalTransaction;
        delete self.__memoQaOriginalTransaction;
      }
      return true;
    })()`, returnByValue:true}, sessionId);
    if (result.exceptionDetails) throw new Error('Owned worker storage fault instrumentation failed');
    return result.result.value === true;
  }
  async ownedMigrationFixture(mode) {
    assert.ok(['seed-invalid-v1','repair-v1','reset-empty'].includes(mode));
    const fixture = await readFile(join(ROOT,'composeApp/src/androidUnitTest/resources/memo-v1.sql'),'utf8');
    const prepare = (async function(mode, fixture) {
      return navigator.locks.request('yeobaek.memo.sqlite.v1', {mode:'exclusive'}, async () => {
        const worker = new Worker('sqlite-worker.js');
        let sequence = 0;
        const request = payload => new Promise((resolve,reject) => {
          const id = ++sequence;
          const timer = setTimeout(() => reject(new Error('Owned migration fixture timeout')),10000);
          worker.onmessage = event => {
            if (event.data.id !== id) return;
            clearTimeout(timer);
            event.data.error ? reject(new Error('Owned migration fixture failed')) : resolve(event.data.results.values);
          };
          worker.postMessage({id,...payload});
        });
        try {
          if (mode === 'seed-invalid-v1') {
            const count = await request({action:'exec',sql:'SELECT COUNT(*) FROM local_note'});
            if (count[0][0] !== 0) throw new Error('Migration fixture requires empty owned app storage');
          }
          await request({action:'begin_transaction'});
          const statements = mode === 'seed-invalid-v1' ?
            ['DROP TABLE pending_mutation','DROP TABLE local_note','DROP TABLE sync_meta',...fixture.split(';').map(x=>x.trim()).filter(Boolean),'ALTER TABLE sync_meta ADD COLUMN generation INTEGER NOT NULL DEFAULT 17'] :
            mode === 'repair-v1' ? ['ALTER TABLE sync_meta DROP COLUMN generation'] :
            ['DELETE FROM pending_mutation','DELETE FROM local_note','UPDATE sync_meta SET cursor=0,next_sequence=1,generation=0'];
          for (const sql of statements) await request({action:'exec',sql});
          await request({action:'end_transaction'});
          return true;
        } finally { worker.terminate(); }
      });
    }).toString();
    assert.equal(await this.evaluate('('+prepare+')('+JSON.stringify(mode)+','+JSON.stringify(fixture)+')'),true);
    this.report.actions.push({browser:this.label,action:'owned-migration-fixture',mode});
  }
  async textVisible(fragment) {
    const {nodes} = await this.page('Accessibility.getFullAXTree');
    return nodes.some(node => !node.ignored && String(node.name?.value || '').includes(fragment));
  }
  async click(name, fallback, role = 'button') {
    if (this.mobile) this.viewport = await this.evaluate('({width:innerWidth,height:visualViewport?.height || innerHeight})');
    let point;
    const until = Date.now() + (name === '메모 삭제 확인' ? 5000 : 1000);
    do { try {
      const {nodes} = await this.page('Accessibility.getFullAXTree');
      const candidates = nodes.filter(node => !node.ignored && node.role?.value === role && node.backendDOMNodeId);
      const target = candidates.filter(node => String(node.name?.value || '') === name).at(-1) ||
        candidates.filter(node => String(node.name?.value || '').includes(name)).at(-1);
      if (target) {
        if (this.mobile) await this.page('DOM.scrollIntoViewIfNeeded', {backendNodeId:target.backendDOMNodeId});
        const {model} = await this.page('DOM.getBoxModel', {backendNodeId:target.backendDOMNodeId});
        const candidate = [(model.content[0] + model.content[4]) / 2, (model.content[1] + model.content[5]) / 2];
        if (model.width > 0 && model.height > 0 && candidate[0] >= 0 && candidate[1] >= 0 &&
            candidate[0] < this.viewport.width && candidate[1] < this.viewport.height) point = candidate;
      }
    } catch {}
      if (!point) await delay(100);
    } while (!point && Date.now() < until);
    const location = point || (this.mobile || name === '메모 삭제 확인' ? null : fallback);
    if (!location) throw new Error('No actionable UI target: ' + name);
    this.report.actions.push({browser:this.label, action:'click', target:name, method:point ? 'accessibility' : 'recorded-coordinate', x:location[0], y:location[1]});
    if (this.mobile) {
      await this.page('Input.dispatchTouchEvent', {type:'touchStart',touchPoints:[{x:location[0],y:location[1]}]});
      await this.page('Input.dispatchTouchEvent', {type:'touchEnd',touchPoints:[]});
    } else {
      await this.page('Input.dispatchMouseEvent', {type:'mousePressed', x:location[0], y:location[1], button:'left', clickCount:1});
      await this.page('Input.dispatchMouseEvent', {type:'mouseReleased', x:location[0], y:location[1], button:'left', clickCount:1});
    }
    await delay(100);
  }
  async fill(name, text, fallback) {
    await this.click(name, fallback, 'textbox');
    const inputProbe = await this.evaluate(`(() => {
      if (!window.__memoQaBeforeInputProbe) {
        window.__memoQaBeforeInputProbe = {count:0};
        document.addEventListener('beforeinput', () => window.__memoQaBeforeInputProbe.count++, true);
      }
      const element = document.activeElement;
      const editable = !!element && !element.disabled && !element.readOnly &&
        (element.isContentEditable || element.tagName === 'TEXTAREA' ||
         (element.tagName === 'INPUT' && !['hidden','button','submit','checkbox','radio'].includes(element.type)));
      return {count:window.__memoQaBeforeInputProbe.count, tag:element?.tagName,
        editable, documentFocused:document.hasFocus()};
    })()`);
    const modifiers = this.mobile ? 2 : process.platform === 'darwin' ? 4 : 2;
    await this.page('Input.dispatchKeyEvent', {type:'keyDown', key:'a', code:'KeyA', windowsVirtualKeyCode:65, modifiers, commands:['selectAll']});
    await this.page('Input.dispatchKeyEvent', {type:'keyUp', key:'a', code:'KeyA', windowsVirtualKeyCode:65, modifiers:0});
    // Compose drains native key and edit events on an animation-frame checkpoint.
    // Let selection propagate before a beforeinput event commits replacement text.
    await delay(150);
    for (const character of text) {
      const key = character === '\n' ? {key:'Enter',code:'Enter',windowsVirtualKeyCode:13} : {key:character,text:character,unmodifiedText:character};
      await this.page('Input.dispatchKeyEvent', {type:'keyDown', ...key});
      await this.page('Input.dispatchKeyEvent', {type:'keyUp', key:key.key, ...(key.code ? {code:key.code,windowsVirtualKeyCode:13} : {})});
    }
    await delay(100);
    const observed = await this.evaluate('window.__memoQaBeforeInputProbe.count');
    this.report.actions.push({browser:this.label, action:'type', target:name, method:'keyboard-events',
      characters:name.includes('토큰') ? 'REDACTED' : text.length,
      focusedTag:inputProbe.tag, editableFocused:inputProbe.editable,
      documentFocused:inputProbe.documentFocused, beforeInputObserved:observed > inputProbe.count});
  }
  async capture(name) {
    const {data} = await this.page('Page.captureScreenshot', {format:'png', captureBeyondViewport:false});
    const file = join(output, this.label + '-' + name + '.png');
    await writeFile(file, Buffer.from(data, 'base64'));
    this.report.captures.push({file, sha256:createHash('sha256').update(Buffer.from(data,'base64')).digest('hex')});
  }
  async offline(value) {
    await this.page('Network.emulateNetworkConditions', {offline:value, latency:0, downloadThroughput:-1, uploadThroughput:-1});
  }
  async failureStructure() {
    const accessibility = await this.page('Accessibility.getFullAXTree');
    const dom = await this.evaluate(`(() => {
      const focused = document.activeElement;
      return {focus:{tag:focused?.tagName,id:focused?.id,role:focused?.getAttribute('role')},
        elements:Array.from(document.querySelectorAll('[role],[aria-hidden],[inert],canvas')).slice(0,2500).map(element => {
          const style = getComputedStyle(element), rect = element.getBoundingClientRect();
          return {tag:element.tagName,id:element.id,role:element.getAttribute('role'),
            ariaHidden:element.getAttribute('aria-hidden'),inert:element.inert,
            hiddenAncestor:!!element.closest('[aria-hidden="true"],[inert]'),
            display:style.display,visibility:style.visibility,width:rect.width,height:rect.height};
        })};
    })()`);
    const file = join(output,this.label + '-failure-accessibility.json');
    await writeFile(file,JSON.stringify(redact({accessibility,dom}),null,2));
    this.report.actions.push({browser:this.label,action:'failure-accessibility-snapshot',file});
  }
  async stop() {
    this.ws?.close();
    for (const request of this.pending.values()) { clearTimeout(request.timer); request.reject(new Error('Browser closing')); }
    this.pending.clear();
    if (this.process?.pid && !this.exited) {
      this.process.kill('SIGTERM');
      for (let i=0; i<50 && !this.exited; i++) await delay(100);
      if (!this.exited) {
        this.process.kill('SIGKILL');
        for (let i=0; i<30 && !this.exited; i++) await delay(100);
      }
    }
    await writeFile(join(output, this.label + '-chrome-stderr.log'), redact(this.stderr));
    this.report.cleanup.push({label:this.label, processStopped:!this.process?.pid || this.exited});
    if (this.process?.pid && !this.exited) throw new Error('Owned Chrome process did not stop');
    this.process?.stderr?.destroy();
  }
}
async function serveProduct() {
  let root;
  const candidates = process.env.MEMO_WEB_DIST ? [process.env.MEMO_WEB_DIST] : ['composeApp/build/dist/js/developmentExecutable', 'composeApp/build/distributions'];
  for (const candidate of candidates) {
    const path = resolve(ROOT, candidate);
    if (!path.startsWith(join(ROOT, 'composeApp', 'build') + sep)) throw new Error('Web output must remain inside composeApp/build');
    try {
      await access(join(path, 'index.html'));
      const resolved = await realpath(path);
      const buildRoot = await realpath(join(ROOT, 'composeApp', 'build'));
      if (!resolved.startsWith(buildRoot + sep)) throw new Error('Web output resolves outside composeApp/build');
      root = resolved; break;
    } catch (error) {
      if (error.message === 'Web output resolves outside composeApp/build') throw error;
    }
  }
  if (!root) throw new Error('NOT_RUN: compile the actual Compose web distribution first');
  const mime = {'.html':'text/html; charset=utf-8','.js':'text/javascript; charset=utf-8','.css':'text/css','.wasm':'application/wasm','.json':'application/json','.png':'image/png','.svg':'image/svg+xml','.woff2':'font/woff2','.otf':'font/otf'};
  const server = createServer(async (request, response) => {
    try {
      if (request.method !== 'GET') { response.writeHead(405); response.end(); return; }
      const name = decodeURIComponent(new URL(request.url, 'http://localhost').pathname);
      const path = await realpath(resolve(root, '.' + (name === '/' ? '/index.html' : name)));
      if (!path.startsWith(root + sep) || !(await stat(path)).isFile()) throw new Error('Invalid path');
      response.writeHead(200, {'Content-Type':mime[extname(path)] || 'application/octet-stream','Cache-Control':'no-cache'});
      response.end(await readFile(path));
    } catch { response.writeHead(404); response.end('Not found'); }
  });
  const port = Number(process.env.MEMO_QA_WEB_PORT || 8081);
  assert(Number.isInteger(port) && port > 0 && port < 65536);
  await new Promise((done, reject) => { server.once('error',reject); server.listen(port,'127.0.0.1',done); });
  return {server, url:'http://127.0.0.1:' + port, root};
}
async function sameProfileTabWrites(a, url) {
  const firstSession = a.session;
  const titleA = '다중 탭 A ' + randomUUID(), titleB = '다중 탭 B ' + randomUUID();
  const initialA = '첫 탭의 원본', initialB = '둘째 탭의 원본';
  const changedA = '첫 탭 변경 👋', changedB = '둘째 탭 변경 📝';
  const createNote = async (title, body) => {
    await a.click('새 메모', [160,104]);
    await a.fill('메모 제목', title, [600,180]);
    await a.fill('메모 본문', body, [600,270]);
    return waitFor(async () => {
      const found = await a.sql('SELECT id,body FROM local_note WHERE title=?', [title]);
      return found.length === 1 && found[0][1] === body ? found[0][0] : false;
    }, 'UI-created same-profile tab fixture');
  };
  const noteA = await createNote(titleA, initialA);
  const {targetId} = await a.call('Target.createTarget', {url:'about:blank'});
  const {sessionId} = await a.call('Target.attachToTarget', {targetId,flatten:true});
  let held = false;
  const activate = async session => { a.session = session; await a.page('Page.bringToFront'); };
  const release = async () => {
    a.session = firstSession;
    await a.evaluate('globalThis.__memoQaReleaseMultiTabLock?.(); delete globalThis.__memoQaReleaseMultiTabLock; true');
    held = false;
  };
  try {
    await activate(sessionId);
    await a.page('Target.setAutoAttach', {autoAttach:true,waitForDebuggerOnStart:false,flatten:true});
    for (const domain of ['Page','Runtime','Network','Accessibility']) await a.page(domain + '.enable');
    await a.page('Page.setLifecycleEventsEnabled', {enabled:true});
    await a.page('Emulation.setDeviceMetricsOverride', {width:1440,height:900,deviceScaleFactor:1,mobile:false});
    await a.navigate(url);
    assert.equal((await a.sql('SELECT body FROM local_note WHERE id=?', [noteA]))[0]?.[0], initialA);
    const noteB = await createNote(titleB, initialB);
    await activate(firstSession);
    // Hold the real origin lock until both independent app models queue their writes.
    await a.evaluate(`new Promise(resolve => navigator.locks.request('yeobaek.memo.sqlite.v1', {mode:'exclusive'},
      () => new Promise(release => { globalThis.__memoQaReleaseMultiTabLock = release; resolve(true); })))`);
    held = true;
    await a.fill('메모 본문', changedA, [600,270]);
    await activate(sessionId);
    await a.fill('메모 본문', changedB, [600,270]);
    await waitFor(async () => {
      const locks = await a.evaluate('navigator.locks.query()');
      return locks.pending.filter(lock => lock.name === 'yeobaek.memo.sqlite.v1').length >= 2;
    }, 'two app tabs queue writes on the same origin lock');
    await release();
    const bothSaved = async () => {
      const values = await a.sql('SELECT id,body FROM local_note WHERE id IN (?,?)', [noteA,noteB]);
      const byId = new Map(values);
      return values.length === 2 && byId.get(noteA) === changedA && byId.get(noteB) === changedB;
    };
    await waitFor(bothSaved, 'both stale tab snapshots commit without image overwrite');
    await a.reload();
    assert.equal(await bothSaved(), true);
    await a.capture('same-profile-tabs-preserved');
    await activate(sessionId);
    await a.reload();
    assert.equal(await bothSaved(), true);
    return {profiles:1,tabs:2,queuedWrites:2,notes:[noteA,noteB],reloads:2};
  } catch (error) {
    await a.capture('same-profile-tab-failure').catch(() => {});
    throw error;
  } finally {
    if (held) await release();
    a.session = firstSession;
    await a.call('Target.closeTarget', {targetId});
    await a.page('Page.bringToFront');
  }
}

async function ownedWebFixture(origin, report) {
  const child = spawn('python3', ['tools/dev.py','fixture-web','--web-origin',origin], {cwd:ROOT, env:process.env, stdio:['pipe','pipe','pipe']});
  child.stdin.on('error', () => {});
  let stderr = '', buffer = '', metadata, timer;
  child.stderr.on('data', chunk => { stderr += chunk; });
  const closed = new Promise(resolve => child.once('close', (code, signal) => resolve({code,signal})));
  const waitClosed = async timeout => {
    let alarm;
    try { return await Promise.race([closed, new Promise(resolve => { alarm = setTimeout(() => resolve(null), timeout); })]); }
    finally { clearTimeout(alarm); }
  };
  const stop = async () => {
    child.stdin.end();
    let result = await waitClosed(180000);
    if (!result) { child.kill('SIGTERM'); result = await waitClosed(30000); }
    if (!result) { child.kill('SIGKILL'); result = await waitClosed(10000); }
    await writeFile(join(output,'owned-fixture-stderr.log'), redact(stderr));
    report.cleanup.push({owned_fixture_report:metadata?.report || null, processStopped:!!result, exit_code:result?.code ?? null});
    if (!result || result.code !== 0) throw new Error('Owned fixture setup/cleanup failed; inspect its local report');
  };
  try {
    metadata = await new Promise((resolve, reject) => {
      // The helper bounds setup at 600 seconds; allow its cleanup to finish.
      timer = setTimeout(() => reject(new Error('Owned fixture startup timed out')), 780000);
      child.once('error', () => reject(new Error('Owned fixture could not start')));
      child.once('close', () => { if (!metadata) reject(new Error('Owned fixture exited before readiness')); });
      let received = false;
      child.stdout.on('data', chunk => {
        if (received) return;
        buffer += chunk;
        if (buffer.length > 65536) { received = true; reject(new Error('Invalid owned fixture protocol')); return; }
        const end = buffer.indexOf('\n');
        if (end < 0) return;
        received = true;
        try {
          const fields = buffer.slice(0,end).split('\t');
          assert.equal(fields.shift(),'MEMO_FIXTURE_V1');
          assert.equal(fields.length,7);
          const values = fields.map(value => Buffer.from(value,'base64url').toString('utf8'));
          assert.equal(values[0],'web');
          const server = new URL(values[4]);
          assert.equal(server.protocol,'http:'); assert.equal(server.hostname,'127.0.0.1');
          assert(server.port && !server.username && !server.password && values[5]);
          assert(resolvePathInsideVerification(values[6]));
          resolve({server:server.origin,token:values[5],report:values[6]});
        } catch { reject(new Error('Invalid owned fixture readiness')); }
      });
    });
    report.owned_fixture = {report:metadata.report, scope:'Dedicated disposable PostgreSQL/Ktor; readiness is not product test success'};
    return {...metadata, stop};
  } catch (error) {
    await stop().catch(cleanup => { report.cleanup.push({owned_fixture_error:String(cleanup.message)}); });
    throw error;
  } finally { clearTimeout(timer); }
}
function resolvePathInsideVerification(path) {
  return resolve(path).startsWith(join(ROOT,'verification') + sep);
}

const protectedWebCases = [
  "initial SQLite schema available",
  "actual web migration failure preserves legacy dirty DB and repaired upgrade preserves operation identity",
  "same profile two tabs serialize queued writes and preserve both edits after reload",
  "Korean/emoji UI edit and SQLite commit",
  "empty-list guidance leads through New memo to a durable editable note",
  "modal hides background accessibility and Tab/Escape dismissal restores editable main tree",
  "IndexedDB commit abort preserves original, input copy, leave cancellation and retry/reload",
  "page reload persistence",
  "browser process restart persistence",
  "delete cancelled and same note remains editable",
  "delete confirmed",
  "isolated API auth/idempotency/payload mismatch",
  "zero-result guidance and Clear search restore the stored list",
  "search selects a seeded note from 120 stored notes",
  "two independent browser profiles synchronize edits both ways",
  "completed synchronization is visible in the list status",
  "offline retention guidance and Retry show progress then synchronized recovery",
  "offline edit, offline reload and reconnect preserve the same note",
  "simultaneous edits preserve original/copy without retry duplicates",
  "confirmed deletion synchronizes a tombstone"
];
function publishWebJUnit(report, completed = false) {
  const escape = value => String(value).replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&apos;'}[char]));
  const seen = new Map();
  for (const row of report.checks) {
    assert(protectedWebCases.includes(row.name) && !seen.has(row.name), 'Unknown or duplicate protected web check');
    seen.set(row.name, row);
  }
  const cleanupFailure = value => {
    if (Array.isArray(value)) return value.some(cleanupFailure);
    return value && typeof value === 'object' && Object.entries(value).some(([key,item]) =>
      (/error/i.test(key) && Boolean(item)) || (['exit_code','returncode'].includes(key) && item !== 0) ||
      item === false || cleanupFailure(item));
  };
  const cleanupFailed = Boolean(cleanupFailure(report.cleanup));
  const success = completed && report.status === 'PASS' && !cleanupFailed &&
    protectedWebCases.every(name => seen.get(name)?.result === 'PASS');
  const rows = protectedWebCases.map(name => ({name, state:seen.get(name)?.result === 'PASS' ? 'PASS' : 'SKIP', reason:'Not executed in this invocation'}));
  // Add an error case only for an observed failure, never a normal-path skip.
  if (report.status === 'FAIL' && report.error) rows.push({name:'invocationFailure',state:'FAIL',reason:'Inspect original product-observations.json and logs'});
  rows.push({name:'ownedResourceCleanup',state:!completed ? 'SKIP' : cleanupFailed ? 'FAIL' : 'PASS',reason:'Owned cleanup not complete or failed'});
  rows.push({name:'invocationCompleted',state:success ? 'PASS' : 'SKIP',reason:'Desktop invocation has not successfully completed'});
  const properties = {run_id:basename(output),raw_report:join(output,'product-observations.json'),
    completion:success ? 'COMPLETE' : 'INCOMPLETE',observed_api:'NOT_APPLICABLE_DESKTOP',
    observed_browser:report.environments.map(item => item.browser?.product || 'UNKNOWN').join(',') || 'UNKNOWN'};
  const propertyXml = Object.entries(properties).map(([name,value]) => '<property name="' + escape(name) + '" value="' + escape(value) + '"/>').join('');
  const cases = rows.map(row => '<testcase classname="memo.protected.web" name="' + escape(row.name) + '">' +
    (row.state === 'PASS' ? '' : '<' + (row.state === 'FAIL' ? 'failure' : 'skipped') + ' message="' + escape(row.reason) + '"/>') + '</testcase>').join('');
  const xml = '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="web" tests="' + rows.length +
    '" failures="' + rows.filter(row => row.state === 'FAIL').length + '" errors="0" skipped="' +
    rows.filter(row => row.state === 'SKIP').length + '"><properties>' + propertyXml + '</properties>' + cases + '</testsuite>\n';
  const directory = join(ROOT,'verification','protected-results');
  for (const target of [join(output,'junit.xml'),join(directory,'web.xml')]) {
    for (let path = target; path !== ROOT; path = dirname(path)) {
      assert(path.startsWith(ROOT + sep), 'Protected result escapes project');
      assert(!existsSync(path) || !lstatSync(path).isSymbolicLink(), 'Protected result path must not traverse a symlink');
    }
    mkdirSync(dirname(target),{recursive:true});
    const temporary = target + '.' + randomUUID() + '.tmp';
    try { writeFileSync(temporary,xml); renameSync(temporary,target); }
    finally { rmSync(temporary,{force:true}); }
  }
}

async function product() {
  const report = {started:new Date().toISOString(), node:process.version, scope:'Actual Compose browser journeys and explicitly isolated API fixture only; visual/native/whole-product acceptance is not established', environments:[], checks:[], actions:[], captures:[], cleanup:[]};
  const profiles = []; const browsers = []; let hosted, ownedFixture;
  publishWebJUnit(report); // All skipped, including completion, before any product action.
  const check = (name, observation) => { report.checks.push({name, result:'PASS', observation}); publishWebJUnit(report); };
  const browser = async label => {
    const profile = await mkdtemp(join(output, label + '-profile-')); profiles.push(profile);
    const value = new Browser(label, profile, report); browsers.push(value);
    await value.start(); await value.navigate(hosted.url);
    return value;
  };
  const rows = (b, id) => b.sql('SELECT id, title, body, deleted FROM local_note WHERE id = ?', [id]);
  try {
    hosted = await serveProduct();
    const supplied = ['MEMO_QA_SERVER','MEMO_QA_TOKEN','MEMO_QA_ISOLATED'].map(name => process.env[name]);
    if (supplied.some(value => value !== undefined)) {
      assert(supplied.every(value => typeof value === 'string' && value.length > 0) && supplied[2] === '1', 'Supply all three dedicated fixture settings; partial settings are never replaced');
    } else {
      ownedFixture = await ownedWebFixture(new URL(hosted.url).origin, report);
      process.env.MEMO_QA_SERVER = ownedFixture.server;
      process.env.MEMO_QA_ISOLATED = '1';
      fixtureToken = ownedFixture.token;
    }
    report.distribution = {path:hosted.root, bundle_sha256:createHash('sha256').update(await readFile(join(hosted.root,'composeApp.js'))).digest('hex')};
    const a = await browser('A');
    check('initial SQLite schema available', {singleton:1});
    await waitFor(() => a.textVisible('생각을 적을 빈 공간입니다'), 'initial empty-list guidance');
    assert.equal(await a.textVisible('새 메모를 눌러 시작해 보세요.'), true);
    assert.equal(await a.textVisible('새 메모'), true);
    await a.capture('initial');
    await a.ownedMigrationFixture('seed-invalid-v1');
    await a.reload();
    await waitFor(() => a.textVisible('기기의 메모를 읽지 못했습니다'), 'actual web migration failure UI');
    assert.deepEqual(await a.sql('SELECT user_version FROM pragma_user_version'),[[1]]);
    assert.deepEqual(await a.sql('SELECT body,local_version,dirty FROM local_note'),[['dirty 본문 👋',7,true]]);
    assert.deepEqual(await a.sql('SELECT op_id,base_revision,attempted FROM pending_mutation'),[['00000000-0000-4000-8000-000000000002',4,true]]);
    await a.capture('migration-failed-original-preserved');
    await a.ownedMigrationFixture('repair-v1');
    await a.reload();
    await waitFor(() => a.textVisible('로컬 초안'), 'actual web app opens upgraded legacy note');
    assert.deepEqual(await a.sql('SELECT user_version FROM pragma_user_version'),[[2]]);
    assert.deepEqual(await a.sql('SELECT cursor,next_sequence,generation FROM sync_meta'),[[4,2,0]]);
    assert.deepEqual(await a.sql('SELECT body,local_version,dirty FROM local_note'),[['dirty 본문 👋',7,true]]);
    assert.deepEqual(await a.sql('SELECT op_id,base_revision,attempted FROM pending_mutation'),[['00000000-0000-4000-8000-000000000002',4,true]]);
    await a.capture('dirty-upgrade-reopened');
    check('actual web migration failure preserves legacy dirty DB and repaired upgrade preserves operation identity', {from:1,to:2});
    await a.ownedMigrationFixture('reset-empty');
    await a.reload();
    check('same profile two tabs serialize queued writes and preserve both edits after reload', await sameProfileTabWrites(a, hosted.url));
    await a.ownedMigrationFixture('reset-empty');
    await a.reload();
    await waitFor(() => a.textVisible('생각을 적을 빈 공간입니다'), 'empty-list guidance immediately before creation');
    assert.equal(await a.textVisible('새 메모를 눌러 시작해 보세요.'), true);
    assert.equal(await a.textVisible('새 메모'), true);
    await a.capture('empty-before-create');
    const body = '실제 브라우저 입력\n한글과 이모지 👋';
    const title = 'QA-' + randomUUID() + ' 긴제목'.repeat(45);
    await a.click('새 메모', [160,104]);
    await a.fill('메모 본문', body, [600,270]);
    await a.fill('메모 제목', title, [600,180]);
    const saved = await waitFor(async () => {
      const result = await a.sql('SELECT id, title, body FROM local_note WHERE title = ?', [title]);
      return result.length === 1 && result[0][2] === body ? result[0] : false;
    }, 'real UI autosave');
    const noteId = saved[0];
    check('Korean/emoji UI edit and SQLite commit', {id:noteId, bodyCharacters:body.length});
    check('empty-list guidance leads through New memo to a durable editable note', {id:noteId, initialCapture:'A-empty-before-create.png'});
    await a.capture('long-title');
    await a.call('Browser.grantPermissions', {origin:new URL(hosted.url).origin, permissions:['clipboardReadWrite','clipboardSanitizedWrite']});
    await a.abortNextDurableCommit();
    const recoveredBody = 'IndexedDB commit 실패 후 보존·복사·재시도 👋';
    await a.fill('메모 본문', recoveredBody, [600,420]);
    await waitFor(() => a.textVisible('기기에 저장하지 못했습니다'), 'visible durable commit error');
    assert.equal((await rows(a,noteId))[0][2], body, 'failed COMMIT must preserve the previous durable image');
    await a.capture('indexeddb-failed-input-retained');
    await a.click('텍스트 복사');
    await waitFor(async () => await a.evaluate('navigator.clipboard.readText()') === title + '\n\n' + recoveredBody, 'copy exact unsaved draft');
    await a.click('새 메모', [160,104]);
    await waitFor(() => a.textVisible('저장되지 않은 입력이 있습니다'), 'unsaved navigation warning');
    assert.equal(await a.textVisible('새 메모'), false, 'modal background is absent from accessibility tree');
    for (let index = 0; index < 6; index++) {
      await a.page('Input.dispatchKeyEvent', {type:'keyDown', key:'Tab', code:'Tab', windowsVirtualKeyCode:9});
      await a.page('Input.dispatchKeyEvent', {type:'keyUp', key:'Tab', code:'Tab', windowsVirtualKeyCode:9});
    }
    await a.page('Input.dispatchKeyEvent', {type:'keyDown', key:'Escape', code:'Escape', windowsVirtualKeyCode:27});
    await a.page('Input.dispatchKeyEvent', {type:'keyUp', key:'Escape', code:'Escape', windowsVirtualKeyCode:27});
    await waitFor(() => a.textVisible('기기에 저장하지 못했습니다'), 'Escape restores main accessibility tree');
    await waitFor(async () => !await a.textVisible('저장되지 않은 입력이 있습니다'), 'dismissed modal removed from accessibility tree');
    await a.click('새 메모', [160,104]);
    await waitFor(() => a.textVisible('저장되지 않은 입력이 있습니다'), 'dialog can reopen after keyboard dismissal');
    await a.click('계속 편집');
    await delay(800);
    await waitFor(() => a.textVisible('기기에 저장하지 못했습니다'), 'retained error after navigation cancellation');
    check('modal hides background accessibility and Tab/Escape dismissal restores editable main tree');
    await a.click('저장 재시도');
    await waitFor(async () => (await rows(a,noteId))[0]?.[2] === recoveredBody, 'retry durably commits retained input');
    await a.reload();
    assert.equal((await rows(a,noteId))[0][2], recoveredBody);
    await a.capture('indexeddb-recovered-after-reload');
    check('IndexedDB commit abort preserves original, input copy, leave cancellation and retry/reload', {id:noteId});
    await a.fill('메모 본문', body, [600,420]);
    await waitFor(async () => (await rows(a,noteId))[0]?.[2] === body, 'restore original journey fixture through UI');
    await a.reload();
    assert.equal((await rows(a,noteId))[0][2], body);
    check('page reload persistence', {id:noteId});
    await a.stop();
    const reopened = new Browser('A-reopened', a.profile, report); browsers.push(reopened);
    await reopened.start(); await reopened.navigate(hosted.url + '/#note/' + noteId);
    assert.equal((await rows(reopened,noteId))[0][2], body);
    check('browser process restart persistence', {id:noteId});
    await reopened.capture('reopened');
    await reopened.page('Emulation.setDeviceMetricsOverride', {width:390,height:844,deviceScaleFactor:1,mobile:false});
    await delay(250);
    await reopened.capture('mobile-editor');
    await reopened.page('Emulation.setDeviceMetricsOverride', {width:1440,height:900,deviceScaleFactor:1,mobile:false});
    await delay(250);
    await reopened.click('선택한 메모 삭제', [1392,104]);
    await reopened.capture('delete-dialog');
    await reopened.click('취소', [800,540]);
    const afterCancel = 'QA 취소 후 편집 ' + randomUUID();
    await reopened.fill('메모 제목', afterCancel, [600,180]);
    await waitFor(async () => (await rows(reopened,noteId))[0]?.[1] === afterCancel, 'cancel closes dialog and editing remains possible');
    check('delete cancelled and same note remains editable', {id:noteId});
    await reopened.click('선택한 메모 삭제', [1392,104]);
    await reopened.capture('delete-confirm-dialog');
    await reopened.click('메모 삭제 확인', [900,540]);
    await waitFor(async () => (await rows(reopened,noteId)).length === 0, 'confirmed unsent note deletion');
    check('delete confirmed', {id:noteId});
    const configured = process.env.MEMO_QA_SERVER && fixtureToken && process.env.MEMO_QA_ISOLATED === '1';
    if (!configured) {
      report.status = 'NOT_RUN';
      report.remaining = ['Set MEMO_QA_SERVER/TOKEN/ISOLATED=1 for an empty owned local workspace to run actual two-client sync/offline/conflict journeys'];
    } else {
      const origin = new URL(process.env.MEMO_QA_SERVER);
      assert(['localhost','127.0.0.1','[::1]'].includes(origin.hostname) && ['http:','https:'].includes(origin.protocol) && !origin.username && !origin.password && !origin.search && !origin.hash && origin.pathname === '/');
      const api = async (mutations = [], sinceCursor = 0, expected = 200, token = fixtureToken) => {
        const response = await fetch(origin.origin + '/v1/sync', {method:'POST', headers:{'Content-Type':'application/json','Authorization':'Bearer ' + token}, body:JSON.stringify({sinceCursor,mutations}), signal:AbortSignal.timeout(20000)});
        assert.equal(response.status, expected, 'Unexpected isolated sync status');
        return response.json();
      };
      const initial = await api();
      assert.equal(initial.cursor,0,'Never seed an existing workspace'); assert.equal(initial.changes.length,0);
      report.fixtureLifecycle = ownedFixture ? 'This command owns and removes its dedicated server/database after testing; no user workspace is reused.' : 'Caller must dispose of this dedicated server/database after the run; fixture notes and tombstones are retained. This command must never reuse a user workspace.';
      const fixtures = Array.from({length:120}, (_,index) => ({opId:randomUUID(),noteId:randomUUID(),baseRevision:0,action:'upsert',title:'QA 메모 ' + String(index+1).padStart(3,'0'),body:'검색과 동기화 검증 ' + (index+1)}));
      await api(fixtures.slice(0,100)); await api(fixtures.slice(100));
      const beforeRetry = await api();
      assert.equal((await api(fixtures.slice(0,100))).cursor,beforeRetry.cursor);
      await api([{...fixtures[0],body:'different payload'}],0,409);
      await api([],0,401,'deliberately-wrong-fixture-token');
      check('isolated API auth/idempotency/payload mismatch', {seeded:fixtures.length});
      const connect = async b => {
        await b.click('작업공간 연결',[1340,32]);
        await b.fill('서버 주소',origin.origin,[720,450]);
        await b.fill('작업공간 토큰',fixtureToken,[720,525]);
        await b.click('연결',[900,595]);
        await waitFor(async () => (await b.sql('SELECT COUNT(*) FROM local_note WHERE deleted = 0'))[0]?.[0] === 120, 'real API pull into client');
      };
      await connect(reopened);
      const b = await browser('B'); await connect(b);
      await reopened.fill('제목·본문 검색', 'no-matching-note-' + randomUUID(), [160,180]);
      await waitFor(() => reopened.textVisible('검색 결과가 없습니다'), 'zero-result search guidance');
      assert.equal(await reopened.textVisible('다른 단어로 검색하거나 검색어를 지워 보세요.'), true);
      await reopened.capture('search-zero-guidance');
      await reopened.click('지우기');
      await waitFor(() => reopened.textVisible('120개 중 20개 표시'), 'clear search restores the full-library list');
      const listObservation = {stored:120, visible:20};
      if (!reopened.mobile) {
        await waitFor(async () => {
          if (await reopened.textVisible('다음 20개 더 보기')) return true;
          await reopened.page('Input.dispatchMouseEvent', {
            type:'mouseWheel', x:180, y:680, deltaX:0, deltaY:580,
          });
          return false;
        }, 'scroll through the note list to the next-page button');
        await reopened.click('다음 20개 더 보기');
        await waitFor(() => reopened.textVisible('120개 중 40개 표시'), 'load the next 20 notes');
        await reopened.capture('list-expanded');
        listObservation.visibleAfterLoadMore = 40;
      }
      check('zero-result guidance and Clear search restore the stored list', listObservation);
      const target = fixtures[0].noteId;
      const openOldest = async value => {
        await value.fill('제목·본문 검색','QA 메모 001',[160,180]);
        await value.click('QA 메모 001',[160,250]);
        await waitFor(() => value.evaluate('location.hash') .then(hash => hash === '#note/' + target), 'select seeded search result');
      };
      await openOldest(reopened); await openOldest(b);
      check('search selects a seeded note from 120 stored notes', {id:target, limitation:'Initial visible-page membership is not established by this check'});
      const serverNote = async id => (await api()).changes.find(note => note.id === id);
      await reopened.fill('메모 본문','브라우저 A 입력 👋',[600,270]);
      await waitFor(async () => (await serverNote(target))?.body === '브라우저 A 입력 👋', 'A actual upload');
      await b.reload();
      await waitFor(async () => (await rows(b,target))[0]?.[2] === '브라우저 A 입력 👋', 'B actual download');
      await b.fill('메모 본문','브라우저 B 입력 👋',[600,270]);
      await waitFor(async () => (await serverNote(target))?.body === '브라우저 B 입력 👋', 'B actual upload');
      await reopened.reload();
      await waitFor(async () => (await rows(reopened,target))[0]?.[2] === '브라우저 B 입력 👋', 'A actual download');
      check('two independent browser profiles synchronize edits both ways', {id:target});
      await waitFor(() => reopened.textVisible('작업공간과 동기화됨'), 'successful sync status');
      await reopened.capture('sync-complete-status');
      check('completed synchronization is visible in the list status', {id:target});
      await waitFor(() => reopened.evaluate("(async()=>{if(!navigator.serviceWorker.controller)return false;const c=await caches.open('yeobaek-static-v1');return !!await c.match(new URL('composeApp.js',location.href).href)&&!!await c.match(new URL('sql-wasm.wasm',location.href).href)})()"), 'offline static cache');
      assert.equal(await reopened.evaluate(`(async () => {
        const worker = navigator.serviceWorker.controller;
        if (!worker) return false;
        return new Promise(resolve => {
          const channel = new MessageChannel();
          const timer = setTimeout(() => { channel.port1.close(); resolve(false); }, 20000);
          channel.port1.onmessage = event => {
            clearTimeout(timer); channel.port1.close(); resolve(event.data?.complete === true);
          };
          worker.postMessage({action:'cache-assets', urls:performance.getEntriesByType('resource').map(entry => entry.name)}, [channel.port2]);
        });
      })()`), true, 'all loaded static assets must finish caching before offline reload');
      await reopened.offline(true);
      await reopened.fill('메모 본문','오프라인 유지 👋',[600,270]);
      await waitFor(async () => (await rows(reopened,target))[0]?.[2] === '오프라인 유지 👋', 'offline durable write');
      assert.equal((await serverNote(target)).body,'브라우저 B 입력 👋');
      await reopened.reload();
      assert.equal((await rows(reopened,target))[0][2],'오프라인 유지 👋');
      await waitFor(() => reopened.textVisible('서버에 연결하지 못했습니다. 메모는 기기에 보관됩니다.'), 'offline error explains durable retention');
      assert.equal(await reopened.textVisible('동기화 재시도'), true);
      await reopened.capture('offline-reload');
      await reopened.offline(false);
      await reopened.page('Network.emulateNetworkConditions', {offline:false,latency:1000,downloadThroughput:-1,uploadThroughput:-1});
      await reopened.click('동기화 재시도');
      await waitFor(() => reopened.textVisible('동기화 중…'), 'manual retry shows synchronization in progress');
      await reopened.capture('sync-retry-progress');
      await waitFor(() => reopened.textVisible('작업공간과 동기화됨'), 'manual retry completes visibly');
      assert.equal(await reopened.textVisible('동기화 재시도'), false);
      await reopened.capture('sync-retry-complete');
      check('offline retention guidance and Retry show progress then synchronized recovery', {id:target});
      await reopened.offline(false); await reopened.reload();
      await waitFor(async () => (await serverNote(target))?.body === '오프라인 유지 👋', 'reconnect upload');
      await b.reload();
      await waitFor(async () => (await rows(b,target))[0]?.[2] === '오프라인 유지 👋', 'second client sees recovery');
      check('offline edit, offline reload and reconnect preserve the same note', {id:target});
      await reopened.offline(true); await b.offline(true);
      await reopened.fill('메모 본문','동시 입력 A',[600,270]);
      await b.fill('메모 본문','동시 입력 B',[600,270]);
      await waitFor(async () => (await rows(reopened,target))[0]?.[2] === '동시 입력 A' && (await rows(b,target))[0]?.[2] === '동시 입력 B', 'both offline edits committed');
      await reopened.offline(false); await reopened.reload();
      await waitFor(async () => (await serverNote(target))?.body === '동시 입력 A', 'first conflict participant upload');
      await b.offline(false); await b.reload();
      const preserved = await waitFor(async () => (await api()).changes.find(note => note.conflictOf === target && note.body === '동시 입력 B'), 'server conflict copy');
      assert.equal((await serverNote(target)).body,'동시 입력 A');
      await b.reload();
      assert.equal((await api()).changes.filter(note => note.conflictOf === target && note.body === '동시 입력 B').length,1);
      check('simultaneous edits preserve original/copy without retry duplicates', {original:target,copy:preserved.id});
      await b.capture('conflict-copy');
      await reopened.click('선택한 메모 삭제',[1392,104]); await reopened.click('메모 삭제 확인',[900,540]);
      await waitFor(async () => (await serverNote(target))?.deleted === true,'server tombstone');
      await b.reload();
      await waitFor(async () => (await rows(b,target))[0]?.[3] === true,'other client receives tombstone');
      check('confirmed deletion synchronizes a tombstone', {id:target});
      report.status = 'PASS';
    }
  } catch (error) {
    report.status = String(error.message).startsWith('NOT_RUN:') ? 'NOT_RUN' : 'FAIL';
    report.error = String(error.stack);
    for (const value of browsers) if (!value.exited && value.ws) {
      try { await value.capture('failure'); await value.failureStructure(); } catch {}
    }
  } finally {
    for (const value of browsers.reverse()) { try { await value.stop(); } catch (error) { report.status='FAIL'; report.cleanup.push({error:String(error.message)}); } }
    if (hosted) await new Promise(done => hosted.server.close(done));
    if (ownedFixture) {
      try { await ownedFixture.stop(); }
      catch (error) { report.status='FAIL'; report.cleanup.push({error:String(error.message)}); }
    }
    const stopped = browsers.every(value => value.exited);
    if (stopped) for (const profile of profiles) await rm(profile,{recursive:true,force:true});
    report.cleanup.push({profilesRemoved:stopped});
    report.finished = new Date().toISOString();
    await writeFile(join(output,'product-observations.json'), JSON.stringify(redact(report),null,2));
    publishWebJUnit(report,true);
    console.log(JSON.stringify({status:report.status,evidence:join(output,'product-observations.json')}));
    process.exitCode = report.status === 'PASS' ? 0 : report.status === 'FAIL' ? 1 : 2;
  }
}


async function mobileProduct() {
  const env = process.env;
  assert.equal(env.MEMO_MOBILE_OWNED, '1', 'Only a fresh driver-owned AVD is permitted');
  assert(['phase1','phase2'].includes(env.MEMO_MOBILE_PHASE));
  assert.match(env.MEMO_MOBILE_RUN || '', /^[a-f0-9]{32}$/);
  const phase = env.MEMO_MOBILE_PHASE, runId = env.MEMO_MOBILE_RUN;
  const checkpoint = resolve(env.MEMO_MOBILE_CHECKPOINT || '');
  assert(checkpoint.startsWith(join(ROOT,'verification','android') + sep) && basename(checkpoint) === 'mobile-checkpoint.json');
  const cdp = new URL(env.MEMO_MOBILE_CDP || '');
  assert(cdp.protocol === 'http:' && cdp.hostname === '127.0.0.1' && cdp.port && !cdp.username && !cdp.password && cdp.pathname === '/' && !cdp.search && !cdp.hash);
  assert.match(env.MEMO_QA_WEB_PORT || '', /^[0-9]+$/);
  assert.equal(env.MEMO_QA_ISOLATED, '1');
  fixtureToken = env.MEMO_QA_TOKEN || '';
  assert(fixtureToken);
  const server = new URL(env.MEMO_QA_SERVER || '');
  assert(server.protocol === 'http:' && server.hostname === '127.0.0.1' && server.port && server.pathname === '/' && !server.username && !server.password && !server.search && !server.hash);
  const report = {run_id:runId,phase,started:new Date().toISOString(),scope:'Actual Android Chrome selected basic/restart/offline journeys only; no desktop-20 or latest-browser certification',checks:[],actions:[],captures:[],environments:[],cleanup:[],status:'NOT_RUN'};
  const check = name => report.checks.push({name,result:'PASS'});
  let hosted, b, stage = 'setup';
  try {
    hosted = await serveProduct();
    const digest = createHash('sha256').update(await readFile(join(hosted.root,'composeApp.js'))).digest('hex');
    stage = 'devtools';
    const version = await waitFor(async () => {
      const response = await fetch(new URL('json/version',cdp), {signal:AbortSignal.timeout(3000)});
      assert(response.ok); return response.json();
    }, 'owned Android Chrome DevTools readiness', 45000);
    assert.match(version['User-Agent'] || '', /Android/);
    assert.match(version.Browser || '', /^Chrome\/[0-9.]+$/);
    const observed = version.Browser.split('/')[1];
    report.observed_browser = observed;
    report.observed_user_agent = version['User-Agent'];
    report.observed_android_package = version['Android-Package'];
    assert.equal(version['Android-Package'],'com.android.chrome','DevTools must identify the owned Chrome package');
    assert.equal(observed,env.MEMO_MOBILE_CHROME_VERSION,'Package and actual DevTools versions must match');
    const tuple = value => value.split('.').map(Number);
    const minimum = tuple('158.0.8127.92'), actual = tuple(observed);
    const current = minimum.reduce((answer,n,i) => answer || Math.sign((actual[i] || 0)-n),0) >= 0;
    report.latest_stable = {required:'158.0.8127.92',observed,status:current ? 'PASS' : 'NOT_RUN',
      reason:current ? 'Version predicate only; selected flows do not certify all browser requirements' : 'Required browser version unavailable; old-browser basic results are separate'};
    const socket = new URL(version.webSocketDebuggerUrl);
    report.observed_browser_endpoint_path = socket.pathname;
    const browserEndpoint = socket.pathname === '/devtools/browser' || /^\/devtools\/browser\/[^/]+$/.test(socket.pathname);
    assert(socket.protocol === 'ws:' && !socket.username && !socket.password && !socket.search && !socket.hash && browserEndpoint);
    socket.host = cdp.host; socket.search = ''; socket.hash = '';
    b = new Browser('Mobile-' + phase, null, report);
    await b.start(socket.href);
    stage = 'flow';
    const connect = async () => {
      if (await b.textVisible('목록으로')) await b.click('목록으로');
      await waitFor(() => b.textVisible('작업공간 연결'),'connection action available');
      await b.click('작업공간 연결');
      await b.fill('서버 주소',server.origin);
      await b.fill('작업공간 토큰',fixtureToken);
      await b.click('연결');
      await waitFor(() => b.textVisible('작업공간과 동기화됨'), 'mobile real workspace connected');
    };
    const remoteBody = async id => {
      const response = await fetch(server.origin + '/v1/sync', {method:'POST',
        headers:{'Content-Type':'application/json',Authorization:'Bearer ' + fixtureToken},
        body:JSON.stringify({sinceCursor:0,mutations:[]}),signal:AbortSignal.timeout(10000)});
      assert.equal(response.status,200);
      return (await response.json()).changes.find(note => note.id === id)?.body;
    };
    if (phase === 'phase1') {
      await b.navigate(hosted.url);
      await connect();
      await b.click('새 메모');
      const title = 'Mobile-' + runId, body = '실제 모바일 저장 👋 ' + runId;
      await b.fill('메모 제목',title);
      await b.fill('메모 본문',body);
      report.mobile_editor_observation = {
        rows:await b.sql('SELECT id,title,body,deleted FROM local_note WHERE title LIKE ? LIMIT 5',['Mobile-%']),
        textboxes:(await b.page('Accessibility.getFullAXTree')).nodes.filter(node =>
          !node.ignored && node.role?.value === 'textbox' && ['메모 제목','메모 본문'].includes(node.name?.value))
          .map(node => ({name:node.name?.value,value:node.value?.value}))
      };
      const row = await waitFor(async () => {
        const rows = await b.sql('SELECT id,title,body FROM local_note WHERE title = ? AND deleted = 0',[title]);
        return rows.length === 1 && rows[0][2] === body ? rows[0] : false;
      }, 'mobile real UI IndexedDB-backed commit');
      await waitFor(async () => await remoteBody(row[0]) === body,'mobile initial real server upload');
      check('actual mobile UI write and server upload');
      // Keep the original unpaced creation above, then exercise replacements in
      // both fields so stale peer values cannot be hidden by the later reload.
      await b.fill('메모 제목','Mobile-alt-' + runId);
      await b.fill('메모 본문',body + ' · 빠른 필드 전환');
      await b.fill('메모 제목',title);
      await b.fill('메모 본문',body);
      await waitFor(async () => {
        const saved = (await b.sql('SELECT title,body FROM local_note WHERE id = ?',[row[0]]))[0];
        return saved?.[0] === title && saved?.[1] === body;
      },'mobile rapid title/body replacement preserves both fields');
      await waitFor(async () => await remoteBody(row[0]) === body,'mobile rapid replacements upload the exact final body');
      check('mobile rapid title/body replacement preserves both exact final values');
      await b.reload();
      await waitFor(() => b.textVisible(body), 'mobile page reload content');
      check('mobile page reload persistence');
      // Reuse the existing cache-assets request/reply protocol; controller install is asynchronous.
      await waitFor(() => b.evaluate('!!navigator.serviceWorker.controller'),'mobile service worker controller');
      assert.equal(await b.evaluate("(async()=>{if(!navigator.serviceWorker.controller)return false;return new Promise(resolve=>{const ch=new MessageChannel();const t=setTimeout(()=>resolve(false),20000);ch.port1.onmessage=e=>{clearTimeout(t);ch.port1.close();resolve(e.data?.complete===true)};navigator.serviceWorker.controller.postMessage({action:'cache-assets',urls:performance.getEntriesByType('resource').map(e=>e.name)},[ch.port2])})})()"),true);
      await b.offline(true);
      const offlineBody = body + ' · 오프라인 보존';
      await b.fill('메모 본문',offlineBody);
      await waitFor(async () => (await b.sql('SELECT body FROM local_note WHERE id = ?',[row[0]]))[0]?.[0] === offlineBody,'mobile offline durable commit');
      assert.equal(await remoteBody(row[0]),body);
      await b.reload();
      await waitFor(() => b.textVisible(offlineBody),'mobile offline reload content');
      await b.capture('offline-reloaded');
      check('mobile offline edit and offline reload persistence');
      const data = {run_id:runId,origin:hosted.url,bundle_sha256:digest,note_id:row[0],title,body:offlineBody,chrome_version:observed};
      await writeFile(checkpoint + '.tmp',JSON.stringify(data),{mode:0o600});
      await rename(checkpoint + '.tmp',checkpoint);
    } else {
      const saved = JSON.parse(await readFile(checkpoint,'utf8'));
      assert.equal(saved.run_id,runId); assert.equal(saved.origin,hosted.url);
      assert.equal(saved.bundle_sha256,digest); assert.equal(saved.chrome_version,observed);
      assert.equal(saved.title,'Mobile-' + runId);
      assert.equal(saved.body,'실제 모바일 저장 👋 ' + runId + ' · 오프라인 보존');
      // The Python owner must force-stop and relaunch Chrome between invocations.
      // A new target uses the same app profile/origin; token is reentered via real UI.
      await b.offline(true);
      await b.navigate(hosted.url + '/#note/' + saved.note_id);
      await waitFor(() => b.textVisible(saved.body),'mobile Chrome process restart restores offline body');
      assert.deepEqual((await b.sql('SELECT title,body FROM local_note WHERE id = ?',[saved.note_id]))[0],[saved.title,saved.body]);
      await b.capture('process-restart-offline');
      check('same Chrome app profile retains IndexedDB body after owner process restart');
      assert.equal(await remoteBody(saved.note_id),'실제 모바일 저장 👋 ' + runId,'Offline edit must not already be present remotely before reconnection');
      await b.offline(false);
      report.connection_after_restart = 'Workspace credentials entered through actual UI; sessionStorage token persistence is not claimed';
      await connect();
      await waitFor(async () => await remoteBody(saved.note_id) === saved.body,'mobile retained offline body uploads exactly');
      await b.capture('reconnected');
      check('mobile offline edit retransmits exactly to real server after restart');
    }
    report.status = 'PASS';
  } catch (error) {
    report.status = stage === 'devtools' || String(error.message).startsWith('NOT_RUN:') ? 'NOT_RUN' : 'FAIL';
    report.error = String(error.stack);
    if (b?.session) {
      // A partially entered credential is not safely masked by full-token replacement.
      if (await b.textVisible('작업공간 토큰')) {
        report.diagnostics.push({kind:'failure-detail-omitted',reason:'Connection input can contain private partial credentials'});
      } else {
        await b.capture('failed-' + phase).catch(failure => report.diagnostics.push({kind:'failure-capture-error',error:String(failure)}));
        await b.failureStructure().catch(failure => report.diagnostics.push({kind:'failure-structure-error',error:String(failure)}));
      }
      try { report.failure_local_rows = await b.sql('SELECT id,title,body,deleted FROM local_note WHERE deleted = 0 LIMIT 5'); }
      catch (failure) { report.diagnostics.push({kind:'failure-storage-observation-error',error:String(failure)}); }
    }
  } finally {
    if (b?.ws) {
      // Never Browser.close/clear app data here; Python owns the actual restart.
      b.ws.close();
      for (const pending of b.pending.values()) { clearTimeout(pending.timer); pending.reject(new Error('Mobile CDP detached')); }
      b.pending.clear();
    }
    if (hosted) await new Promise(done => hosted.server.close(done));
    report.finished = new Date().toISOString();
    const path = join(output,'mobile-observations.json');
    await writeFile(path + '.tmp',JSON.stringify(redact(report),null,2),{mode:0o600});
    await rename(path + '.tmp',path);
    console.log(JSON.stringify({status:report.status,evidence:path,run_id:runId,phase,latest_stable:report.latest_stable,observed_browser:report.observed_browser}));
    process.exitCode = report.status === 'PASS' ? 0 : report.status === 'FAIL' ? 1 : 2;
  }
}

if (mode === '--prototype') await runPrototype(join(output,'prototype'));
else if (mode === '--mobile-product') await mobileProduct();
else await product();

async function runPrototype(outputDirectory) {

// No packages, servers, product writes, or shared browser profiles.
const out = resolve(outputDirectory);
await mkdir(out, {recursive:true});
const report = {started:new Date().toISOString(), node:process.version, scope:'prototype runner; no visual-quality or product compliance verdict', checks:[], captures:[], cleanup:{}};
let child, profile, ws, exited=false, stderr='';
const sleep = ms => new Promise(r=>setTimeout(r,ms));
const pending = new Map(); let sequence=0;
function cdp(method, params={}, sessionId) {
  return new Promise((resolve,reject)=>{
    const id=++sequence;
    const timer=setTimeout(()=>{pending.delete(id);reject(new Error(`CDP timeout: ${method}`));},10000);
    pending.set(id,{resolve,reject,timer});
    ws.send(JSON.stringify({id,method,params,...(sessionId?{sessionId}:{})}));
  });
}
try {
  if(process.argv.length!==3 || process.argv[2]!=='--prototype') throw new Error('Usage: node qa-tools/browser-check.mjs --prototype; product checks are not implemented');
  if(typeof WebSocket!=='function') throw new Error('Node global WebSocket required (use Node 22+)');
  const target=resolve('docs/memo/mockup.html');
  report.source={path:'docs/memo/mockup.html',sha256:createHash('sha256').update(await readFile(target)).digest('hex'),url:pathToFileURL(target).href};
  profile=await mkdtemp(join(tmpdir(),'memo-cdp-'));
  report.profile=profile;
  report.chrome='/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
  const args=['--headless=new','--remote-debugging-port=0',`--user-data-dir=${profile}`,'--no-first-run','--no-default-browser-check','about:blank'];
  report.args=args;
  child=spawn(report.chrome,args,{env:browserEnv,stdio:['ignore','ignore','pipe']});
  report.pid=child.pid;
  let launchError;
  child.on('error',e=>{launchError=e;exited=true;});
  child.on('exit',(code,signal)=>{exited=true;report.chromeExit={code,signal};});
  child.stderr.on('data',b=>{stderr+=b.toString();});
  let portInfo;
  for(let i=0;i<100;i++) {
    if(launchError) throw launchError;
    if(exited) throw new Error('Chrome exited before CDP became available');
    try {portInfo=(await readFile(join(profile,'DevToolsActivePort'),'utf8')).trim().split('\n');break;} catch {await sleep(100);}
  }
  if(!portInfo) throw new Error('Chrome startup timeout');
  ws=new WebSocket(`ws://127.0.0.1:${portInfo[0]}${portInfo[1]}`);
  await new Promise((res,rej)=>{const timer=setTimeout(()=>rej(new Error('WebSocket connection timeout')),10000);ws.addEventListener('open',()=>{clearTimeout(timer);res();},{once:true});ws.addEventListener('error',()=>{clearTimeout(timer);rej(new Error('WebSocket connection failed'));},{once:true});});
  ws.addEventListener('message',e=>{const m=JSON.parse(e.data);const p=pending.get(m.id);if(p){clearTimeout(p.timer);pending.delete(m.id);m.error?p.reject(new Error(JSON.stringify(m.error))):p.resolve(m.result);}});
  report.browser=await cdp('Browser.getVersion');
  const {targetId}=await cdp('Target.createTarget',{url:'about:blank'});
  const {sessionId}=await cdp('Target.attachToTarget',{targetId,flatten:true});
  const call=(method,params)=>cdp(method,params,sessionId);
  const evaluate=async expression=>{const r=await call('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});if(r.exceptionDetails)throw new Error(JSON.stringify(r.exceptionDetails));return r.result.value;};
  const check=async(name,expression)=>{const observed=await evaluate(expression);report.checks.push({name,...observed});await writeFile(join(out,'prototype-observations.json'),JSON.stringify(report,null,2));};
  const click=id=>evaluate(`document.getElementById(${JSON.stringify(id)}).click()`);
  const input=(id,value,event='input')=>evaluate(`(()=>{const e=document.getElementById(${JSON.stringify(id)});e.value=${JSON.stringify(value)};e.dispatchEvent(new Event(${JSON.stringify(event)},{bubbles:true}));})()`);
  await call('Page.enable');
  for(const [width,height] of [[390,844],[1440,900]]) {
    await call('Emulation.setDeviceMetricsOverride',{width,height,deviceScaleFactor:1,mobile:false});
    await call('Page.navigate',{url:report.source.url});
    let ready=false;
    for(let i=0;i<100;i++){if(await evaluate(`document.readyState==='complete' && !!document.querySelector('.note')`)){ready=true;break;}await sleep(50);}
    if(!ready)throw new Error('Prototype DOM readiness timeout');
    await evaluate('document.fonts.ready');
    await sleep(100);
    const png=await call('Page.captureScreenshot',{format:'png',captureBeyondViewport:false});
    const path=join(out,`prototype-${width}x${height}.png`);
    await writeFile(resolve(path),Buffer.from(png.data,'base64'));report.captures.push(path);
    await check(`dimensions-${width}x${height}`,`(()=>{const d=document.documentElement;const ids=['workspace','noteScroll','notes'];return {pass:innerWidth===${width}&&innerHeight===${height}&&d.scrollWidth<=innerWidth,viewport:{width:innerWidth,height:innerHeight},document:{width:d.scrollWidth,height:d.scrollHeight},regions:ids.map(id=>{const e=document.getElementById(id),r=e.getBoundingClientRect();return {id,x:r.x,y:r.y,width:r.width,height:r.height,clientHeight:e.clientHeight,scrollHeight:e.scrollHeight,overflow:getComputedStyle(e).overflowY}})}})()`);
    await click('manyNotes');
    await check(`120-initial-${width}`,`({pass:document.querySelectorAll('.note').length===20&&document.getElementById('count').textContent==='120',count:document.getElementById('count').textContent,rendered:document.querySelectorAll('.note').length})`);
    await check(`scroll-${width}`,`(()=>{const e=document.getElementById('noteScroll');e.scrollTop=e.scrollHeight;return {pass:e.scrollTop>0,top:e.scrollTop,client:e.clientHeight,total:e.scrollHeight}})()`);
    for(let i=0;i<5;i++) await click('loadMore');
    await check(`120-expanded-${width}`,`({pass:document.querySelectorAll('.note').length===120&&document.getElementById('loadMore').classList.contains('hidden'),rendered:document.querySelectorAll('.note').length,info:document.getElementById('listInfo').textContent})`);
    await click('manyNotes');
    await input('search','메모 120 ·');
    await check(`search-beyond-first-page-${width}`,`({pass:document.querySelectorAll('.note').length===1&&document.querySelector('.note strong').textContent.startsWith('메모 120 ·'),titles:[...document.querySelectorAll('.note strong')].map(e=>e.textContent),info:document.getElementById('listInfo').textContent})`);
    await click('reset');
    for(const [query,count] of [['mem',1],[' MEM ',1],['회의',1],['다음주',0],['   ',3],['',3]]){await input('search',query);await check(`search-${width}-${query}`,`({pass:document.querySelectorAll('.note').length===${count},query:document.getElementById('search').value,titles:[...document.querySelectorAll('.note strong')].map(e=>e.textContent)})`);}
    await evaluate(`document.querySelectorAll('.note')[1].click()`);
    await evaluate(`document.getElementById('body').focus();document.getElementById('body').select()`);
    await call('Input.insertText',{text:'CDP 키보드 입력 🙂'});
    await check(`keyboard-edit-${width}`,`({pass:document.getElementById('body').value==='CDP 키보드 입력 🙂'&&document.querySelector('.note.selected .preview').textContent==='CDP 키보드 입력 🙂',body:document.getElementById('body').value})`);
    await input('title','QA 편집 제목');
    await input('body','QA 본문\n한글 🙂');
    await check(`selection-edit-${width}`,`({pass:document.querySelector('.note.selected strong').textContent==='QA 편집 제목'&&document.getElementById('body').value==='QA 본문\\n한글 🙂',title:document.getElementById('title').value,body:document.getElementById('body').value})`);
    await click('delete');
    await check(`delete-target-${width}`,`({pass:document.getElementById('confirmDelete').open&&document.getElementById('deleteTitle').textContent==='QA 편집 제목',targetTitle:document.getElementById('deleteTitle').textContent})`);
    await click('cancelDelete');
    await check(`delete-cancel-${width}`,`({pass:document.querySelectorAll('.note').length===3&&!document.getElementById('confirmDelete').open})`);
    await click('delete');await click('confirmDeleteButton');
    await check(`delete-confirm-${width}`,`({pass:document.querySelectorAll('.note').length===2&&!document.getElementById('notes').textContent.includes('QA 편집 제목')})`);
    await input('scenario','localError','change');
    await evaluate(`document.querySelector('.note').click()`);
    await input('body','미저장 입력 🙂');await click('create');
    await check(`unsaved-warning-${width}`,`({pass:document.getElementById('unsaved').open,body:document.getElementById('body').value})`);
    await click('keep');
    await check(`unsaved-cancel-${width}`,`({pass:!document.getElementById('unsaved').open&&document.getElementById('body').value==='미저장 입력 🙂',body:document.getElementById('body').value})`);
    await click('retry');
    await evaluate(`document.querySelectorAll('.note')[1].click();document.querySelectorAll('.note')[0].click()`);
    await check(`recovery-${width}`,`({pass:document.getElementById('body').value==='미저장 입력 🙂'&&document.getElementById('status').dataset.status==='success',body:document.getElementById('body').value,status:document.getElementById('status').textContent,limitation:'in-memory prototype retry only; no durable-storage claim'})`);
  }
  report.status=report.checks.every(c=>c.pass)?'PASS':'FAIL';
} catch(e) {report.status='BLOCKED';report.error=e.stack;}
finally {
  for(const p of pending.values()){clearTimeout(p.timer);p.reject(new Error('Runner closing'));}pending.clear();
  ws?.close();
  if(child?.pid&&!exited){child.kill('SIGTERM');for(let i=0;i<30&&!exited;i++)await sleep(100);if(!exited){child.kill('SIGKILL');for(let i=0;i<30&&!exited;i++)await sleep(100);}}
  report.cleanup.processStopped=child?.pid?exited:true;
  if(profile&&report.cleanup.processStopped){await rm(profile,{recursive:true,force:true});report.cleanup.profileRemoved=true;}
  report.finished=new Date().toISOString();
  await writeFile(join(out,'chrome-stderr.log'),stderr);
  await writeFile(join(out,'prototype-observations.json'),JSON.stringify(report,null,2));
  console.log(JSON.stringify({status:report.status,evidence:join(out,'prototype-observations.json'),cleanup:report.cleanup}));
  process.exitCode=report.status==='PASS'?0:report.status==='FAIL'?1:2;
}

}

