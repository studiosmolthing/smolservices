import { test, expect } from '@playwright/test';

test('play Tiny CEO with the real backend', async ({ page }, testInfo) => {
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected', {timeout: 30_000});
  if(testInfo.project.name==='mobile'){
    const viewport=page.locator('.office-map-viewport');
    const overflow=()=>viewport.evaluate(el=>el.scrollWidth>el.clientWidth+1);
    await expect.poll(overflow).toBe(true);
    await page.getByRole('button',{name:'Fit office'}).click();await expect.poll(overflow).toBe(false);
    await page.getByRole('button',{name:'Detail view'}).click();await expect.poll(overflow).toBe(true);
    // A real touch gesture pans the map without opening a prop or birb.
    await viewport.scrollIntoViewIfNeeded();
    const box=await viewport.boundingBox();
    const y=Math.max(24,Math.min(box.y+80,(page.viewportSize()?.height??800)-40));
    const startX=box.x+box.width*.78,endX=box.x+box.width*.22;
    const before=await viewport.evaluate(el=>el.scrollLeft);
    const cdp=await page.context().newCDPSession(page);
    try {
      await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:startX,y}]});
      for(let step=1;step<=6;step++)await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:startX+(endX-startX)*step/6,y}]});
      await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
      await expect.poll(()=>viewport.evaluate(el=>el.scrollLeft)).toBeGreaterThan(before+10);
      await expect(page.getByRole('dialog')).toHaveCount(0);
    }finally{await cdp.detach();}
  }
  if(testInfo.project.name==='mobile'){
    const viewport=page.locator('.office-map-viewport'),canvas=page.locator('.office-canvas');
    const dock=page.getByRole('navigation',{name:'Game controls'});
    await page.getByRole('button',{name:/Play full screen/}).click();
    await expect(page.locator('.roster')).toBeHidden();
    await expect(dock).toBeVisible();
    // Fit includes the entire room, with no page scrolling or clipping, in both orientations.
    const fits=async()=>viewport.evaluate(el=>el.scrollWidth<=el.clientWidth+1&&el.scrollHeight<=el.clientHeight+1);
    const portrait=page.viewportSize();
    for(const size of [portrait,{width:844,height:390}]){
      await page.setViewportSize(size);
      await page.getByRole('button',{name:'Fit office'}).click();
      await expect.poll(fits).toBe(true);
      await expect.poll(()=>canvas.evaluate(el=>el.getBoundingClientRect().height)).toBeGreaterThan(50);
      const frame=await dock.boundingBox();
      expect(frame.y+frame.height).toBeLessThanOrEqual(size.height);
      expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1)).toBeTruthy();
      await page.getByRole('button',{name:'Detail view'}).click();
      await expect.poll(()=>viewport.evaluate(el=>el.scrollWidth>el.clientWidth+1||el.scrollHeight>el.clientHeight+1)).toBe(true);
    }
    await page.setViewportSize(portrait);
    await page.getByRole('button',{name:/Exit game/}).click();
    await expect(page.locator('.roster')).toBeVisible();
  }
  await page.getByRole('button', {name: /Recruit birb/}).click();
  await page.getByPlaceholder('e.g. Lulu').fill('Lulu');
  await page.getByRole('button', {name: /Welcome aboard/}).click();
  await expect(page.locator('.birb-card')).toContainText('Lulu');
  await page.locator('.birb-card').getByRole('button', {name: 'Online', exact: true}).click();
  await expect(page.locator('.online-count')).toContainText('1 online');
  if(testInfo.project.name==='mobile')await page.getByRole('button',{name:/Play full screen/}).click();
  await page.getByRole('button', {name: /Ask a birb/}).click();
  const chat = page.getByRole('region', {name: 'Ask a Birb'});
  await chat.getByPlaceholder('Your display name').fill('Demo');
  await chat.getByLabel('Demo email').fill('demo@example.test');
  await chat.getByPlaceholder('Seed questions').fill('Seed question');
  await chat.getByPlaceholder('Hi birb!').fill('Do you sell seeds?');
  await chat.getByRole('button', {name: 'Start chat'}).click();
  await expect(chat).toContainText('Do you sell seeds?');
  await chat.getByRole('button', {name: 'Close chat window'}).click();
  const marker=page.getByRole('button',{name:'Open Lulu inbox: ticket needs attention',exact:true});
  await expect(marker).toHaveAttribute('data-location','workstation',{timeout:15_000});
  await marker.scrollIntoViewIfNeeded();
  await page.screenshot({path:testInfo.outputPath('real-ticket-alert.png')});
  await marker.click();
  await page.getByRole('button', {name: /Accept ticket/}).click({timeout: 15_000});
  await expect(page.locator('.map-ticket-alert:not([hidden])')).toHaveCount(1);
  await page.getByPlaceholder('How can I help?').fill('Yes, of course!');
  await page.getByRole('button', {name: 'Send reply'}).click();
  await expect(page.locator('.conversation')).toContainText('Yes, of course!');
  await expect(page.locator('.map-ticket-alert:not([hidden])')).toHaveCount(0);
  await page.screenshot({path:testInfo.outputPath('real-inbox.png'),fullPage:true});
  await page.getByRole('button', {name: /Close ticket/}).click();
  await page.getByRole('button', {name: 'Confirm close'}).click();
  await expect(page.locator('.conversation')).toContainText('This ticket is closed');
  await page.getByRole('button', {name: 'Close', exact:true}).click();
  if(testInfo.project.name==='mobile'){
    await page.getByRole('navigation',{name:'Game controls'}).getByRole('button',{name:'Team',exact:true}).click();
    await expect(page.locator('.roster')).toBeVisible();
  }
  await expect(page.locator('.birb-card')).toContainText('0/5');
  await expect(page.locator('.map-ticket-alert:not([hidden])')).toHaveCount(0);
  await page.screenshot({path:testInfo.outputPath('real-office.png'),fullPage:true});
  // New browser context in the separate API tests proves isolation; verify PWA install assets.
  const manifest = await page.request.get('/manifest.webmanifest');
  expect(manifest.ok()).toBeTruthy();
  expect((await manifest.json()).display).toBe('standalone');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBeTruthy();
  await page.getByRole('button', {name:'Switch to dark mode'}).click();
  await expect(page.locator('html')).toHaveAttribute('data-theme','dark');
  await page.screenshot({path:testInfo.outputPath('dark-office.png'),fullPage:true});
});

test('installed static PWA shell works offline without ticket data', async ({ page, context }, testInfo) => {
  // Simulate the Safari standalone launch signal; actual Add to Home Screen is OS UI.
  if(testInfo.project.name==='mobile')await page.addInitScript(()=>Object.defineProperty(navigator,'standalone',{value:true,configurable:true}));
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected', {timeout: 30_000});
  if(testInfo.project.name==='mobile')await expect(page.getByRole('navigation',{name:'Game controls'})).toBeVisible();
  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await page.reload();
  await expect(page.getByRole('status')).toContainText('Office connected');
  expect(await page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBeTruthy();
  await context.setOffline(true);
  try {
    await page.reload({waitUntil:'domcontentloaded'});
    await expect(page.getByRole('heading', {name:testInfo.project.name==='mobile'?'Tiny CEO office':'Tiny CEO',exact:true})).toBeVisible();
    await expect(page.getByRole('status')).toContainText('Backend disconnected', {timeout: 15_000});
    await expect(page.getByRole('button', {name:/Recruit birb/})).toBeDisabled();
    expect(await page.evaluate(async () => {
      const cacheNames=await caches.keys();
      const keys=(await Promise.all(cacheNames.map(async name => (await caches.open(name)).keys()))).flat();
      return keys.every(request => !new URL(request.url).pathname.startsWith('/api/') && new URL(request.url).pathname !== '/graphql');
    })).toBeTruthy();
  } finally {
    await context.setOffline(false);
  }
});
