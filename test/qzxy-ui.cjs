const fs = require('node:fs');
const path = require('node:path');
const http = require('node:http');
const assert = require('node:assert/strict');
const { chromium } = require('playwright');

const root = path.resolve(__dirname, '../app/src/main/assets/www');
const server = http.createServer((req, res) => {
  const name = new URL(req.url, 'http://localhost').pathname.slice(1) || 'index.html';
  const file = path.resolve(root, name);
  if (!file.startsWith(root + path.sep) || !fs.existsSync(file)) return res.writeHead(404).end();
  res.setHeader('Content-Type', ({'.js':'text/javascript','.css':'text/css','.html':'text/html'})[path.extname(file)] + '; charset=utf-8');
  res.end(fs.readFileSync(file));
});

(async () => {
  let browser;
  try {
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const base = 'http://127.0.0.1:' + server.address().port;
    browser = await chromium.launch({executablePath: process.env.BROWSER_PATH, headless: true});
    for (const width of [320, 375, 1280]) {
      const page = await browser.newPage({viewport:{width,height:850}});
      const errors = [];
      page.on('pageerror', error => errors.push(error.message));
      await page.route('**/*', route => route.request().url().startsWith(base+'/') ? route.continue() : route.abort());
      await page.addInitScript(() => {
        window.calls = [];
        window.EnergyApp = {
          getState: () => JSON.stringify({mode:'empty'}),
          action(name, value) {
            calls.push([name, value]);
            if(name==='qzxyShow') setTimeout(() => QzxyPage.receive({mode:'live',ready:true,canScan:true}),0);
          }
        };
      });
      await page.goto(base + '/');
      const homeScan = page.getByRole('button', {name:'扫一扫，打开趣智校园扫码'});
      const room = page.getByRole('button', {name:'宿舍与设置'});
      assert.ok((await homeScan.boundingBox()).x < (await room.boundingBox()).x);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width);
      await homeScan.click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyHomeScan','']);
      assert.equal(await page.locator('#page-home').isVisible(), true);
      if (process.env.QZXY_SCREENSHOTS) await page.screenshot({path:path.join(process.env.QZXY_SCREENSHOTS, 'qzxy-home-'+width+'.png')});
      await page.getByRole('button', {name:'查看费用详情',exact:true}).click();
      await page.getByRole('button', {name:/趣智校园充值/}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyRecharge','']);
      await page.getByRole('button', {name:'‹ 今天'}).click();
      await page.getByRole('button', {name:/^趣智校园 设备扫码/}).click();
      await page.locator('#qzxy-login').waitFor({state:'visible'});
      const scan = page.getByRole('button', {name:'扫描设备二维码'});
      assert.ok((await scan.boundingBox()).y < (await page.locator('#qzxy-login').boundingBox()).y);
      await scan.click();
      assert.equal(await page.evaluate(() => calls.at(-1)[0]), 'qzxyScan');
      await page.getByRole('button', {name:/趣智校园充值/}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyRecharge','']);
      await page.locator('#qzxy-phone').fill('13800000000');
      await page.locator('#qzxy-password').fill('synthetic-ui-test');
      await page.locator('#qzxy-submit').click();
      assert.equal(await page.locator('#qzxy-password').inputValue(), '');
      assert.equal(await page.evaluate(() => calls.at(-1)[0]), 'qzxyLogin');
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        phone:'138****0000',balance:'0.00',month:'2026-11',months:['2026-11','2026-10'],rows:[],
        device:{name:'热水器 · 示例寝室',status:'设备空闲。',action:'start'}}));
      await page.getByRole('button', {name:'确认开启用水'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','start']);
      if (process.env.QZXY_SCREENSHOTS) await page.screenshot({path:path.join(process.env.QZXY_SCREENSHOTS, 'qzxy-'+width+'.png')});
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:false,
        device:{name:'热水器 · 示例寝室',status:'正在用水',action:'stop'}}));
      assert.equal(await scan.isVisible(), false);
      await page.getByRole('button', {name:'结束用水'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','stop']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'冷水机 · 示例宿舍',type:'饮水机 · 冷水',status:'设备空闲。',action:'start',drinking:true}}));
      assert.equal(await page.getByText('饮水机 · 冷水', {exact:true}).isVisible(), true);
      await page.getByRole('button', {name:'确认开始接水'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','start']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'洗衣机 · 示例宿舍',type:'洗衣机',status:'请选择模式',action:'washerStart',
          modes:[{id:'wash:test:17',name:'标准洗',price:'3.50',minutes:'30'},{id:'wash:test:18',name:'快洗',price:'2.50',minutes:'15'}]}}));
      const startWash=page.getByRole('button',{name:'确认启动洗衣'});
      assert.equal(await startWash.isEnabled(), false);
      await page.getByLabel('洗衣模式').selectOption('wash:test:17');
      assert.equal(await page.getByText('本次洗衣：标准洗，¥ 3.50，约 30 分钟。').isVisible(), true);
      await startWash.click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','wash:test:17']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'示例洗烘机',type:'洗烘一体机',washDry:true,status:'请选择模式',action:'washerStart',
          modes:[{id:'wash:dry:41',name:'洗烘一体',price:'7.50',minutes:'90',includesDrying:true}]}}));
      const launchDrying=page.getByRole('button',{name:'确认启动所选程序'});
      assert.equal(await launchDrying.isEnabled(), false);
      await page.getByLabel('洗烘模式').selectOption('wash:dry:41');
      assert.equal(await page.getByText('本次所选程序：洗烘一体，¥ 7.50，约 90 分钟。').isVisible(), true);
      await launchDrying.click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','wash:dry:41']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:false,
        device:{name:'洗衣机',status:'启动未确认',action:'check',washerUncertain:true,needsOfficial:true}}));
      assert.equal(await page.getByRole('button',{name:'结束用水'}).isVisible(), false);
      await page.getByRole('button',{name:'已核对订单，重新查询'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyResolveWasher','']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'联网吹风机',type:'吹风机',hairDryer:true,action:'hairStart',status:'请选择套餐',
          modes:[{id:'hair:test:29',name:'电吹风模式一',price:'0.10',minutes:'1'}]}}));
      const startHair=page.getByRole('button',{name:'确认启动吹风',exact:true});
      assert.equal(await startHair.isEnabled(), false);
      const beforeSelect=await page.evaluate(() => calls.length);
      await page.getByLabel('吹风套餐',{exact:true}).selectOption('hair:test:29');
      assert.equal(await page.getByText('本次吹风：电吹风模式一，¥ 0.10，约 1 分钟。').isVisible(), true);
      assert.equal(await page.evaluate(() => calls.length), beforeSelect);
      await startHair.click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','hair:test:29']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:false,
        device:{name:'联网吹风机',type:'吹风机',hairDryer:true,action:'hairStop',status:'正在吹风',hairRefresh:true}}));
      assert.equal(await scan.isVisible(), false);
      await page.getByRole('button',{name:'刷新吹风状态'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','check']);
      await page.getByRole('button',{name:'结束吹风',exact:true}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDeviceAction','hairStop']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:false,
        device:{name:'联网吹风机',type:'吹风机',hairDryer:true,action:'check',status:'尚未确认吹风机已启动',hairUncertain:true,needsOfficial:true}}));
      assert.equal(await startHair.isVisible(), false);
      assert.equal(await page.getByRole('button',{name:'结束吹风',exact:true}).isVisible(), false);
      await page.getByRole('button',{name:'已确认吹风结束'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyResolveHair','']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'联网吹风机',type:'吹风机',hairDryer:true,action:'check',status:'吹风已结束，结算 ¥ 0.10。'}}));
      assert.equal(await scan.isVisible(), true);
      assert.equal(await page.getByRole('button',{name:'已确认吹风结束'}).isVisible(), false);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'吹风机',type:'吹风机',status:'请用官方 App 扫码。',action:'',needsOfficial:true,hairDryer:true,modePreviewLabel:'检查吹风套餐'}}));
      assert.equal(await page.locator('#qzxy-device-action').isVisible(), false);
      assert.equal(await page.locator('#qzxy-mode-label').isVisible(), false);
      const checkHairModes=page.getByRole('button',{name:'检查吹风套餐'});
      await checkHairModes.click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyPreviewModes','']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'吹风机',type:'吹风机',status:'只查询套餐',action:'',needsOfficial:true,hairDryer:true,
          modePreviewLabel:'检查吹风套餐',modePreviewMessage:'已读取候选套餐',previewModes:[{name:'吹风三分钟',price:'1.20',minutes:'3'}]}}));
      assert.equal(await page.getByText(/吹风三分钟/).isVisible(), true);
      assert.match(await page.locator('#qzxy-mode-preview-list').innerText(),/¥ 1\.20/);
      assert.equal(await page.locator('#qzxy-device-action').isVisible(), false);
      await page.getByRole('button',{name:'查看这台吹风机的使用码'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDryerCode','device']);
      await page.getByRole('button',{name:/^吹风机使用码/}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyDryerCode','account']);
      await page.getByRole('button',{name:'到趣智校园 App 核对'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyOfficial','']);
      await page.evaluate(() => QzxyPage.receive({mode:'live',ready:true,connected:true,canScan:true,
        device:{name:'独立烘干机',type:'烘干机',action:'',needsOfficial:true,modePreviewLabel:'检查烘干套餐'}}));
      assert.equal(await page.locator('#qzxy-mode-preview-list').isVisible(), false);
      assert.equal(await page.locator('#qzxy-device-action').isVisible(), false);
      assert.equal(await page.locator('#qzxy-device-dryer-code').isVisible(), false);
      await page.getByRole('button',{name:'检查烘干套餐'}).click();
      assert.deepEqual(await page.evaluate(() => calls.at(-1)), ['qzxyPreviewModes','']);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), width);
      await page.getByRole('button', {name:'‹ 今天'}).click();
      assert.equal(await page.evaluate(() => calls.at(-1)[0]), 'qzxyHide');
      assert.deepEqual(errors, []);
      await page.close();
    }
    console.log('Qzxy UI: scan, recharge, shower, drinking water, wash/dry modes, hair dryer start/stop/recovery and fallback, all layouts passed');
  } finally {
    if (browser) await browser.close();
    server.close();
  }
})().catch(error => { console.error(error); process.exitCode=1; });
