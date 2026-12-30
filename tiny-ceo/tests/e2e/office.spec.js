import { test, expect } from '@playwright/test';

test('play Tiny CEO with the real backend', async ({ page }, testInfo) => {
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected', {timeout: 30_000});
  await page.getByRole('button', {name: /Recruit birb/}).click();
  await page.getByPlaceholder('e.g. Lulu').fill('Lulu');
  await page.getByRole('button', {name: /Welcome aboard/}).click();
  await expect(page.locator('.birb-card')).toContainText('Lulu');
  await page.locator('.birb-card').getByRole('button', {name: 'Online', exact: true}).click();
  await expect(page.locator('.online-count')).toContainText('1 online');
  await page.getByRole('button', {name: /Ask a birb/}).click();
  const chat = page.getByRole('region', {name: 'Ask a Birb'});
  await chat.getByPlaceholder('Your display name').fill('Demo');
  await chat.getByLabel('Demo email').fill('demo@example.test');
  await chat.getByPlaceholder('Seed questions').fill('Seed question');
  await chat.getByPlaceholder('Hi birb!').fill('Do you sell seeds?');
  await chat.getByRole('button', {name: 'Start chat'}).click();
  await expect(chat).toContainText('Do you sell seeds?');
  await chat.getByRole('button', {name: 'Close chat window'}).click();
  await page.getByRole('button', {name: /Inbox/}).first().click();
  await page.getByRole('button', {name: /Accept ticket/}).click({timeout: 15_000});
  await page.getByPlaceholder('How can I help?').fill('Yes, of course!');
  await page.getByRole('button', {name: 'Send reply'}).click();
  await expect(page.locator('.conversation')).toContainText('Yes, of course!');
  await page.screenshot({path:testInfo.outputPath('real-inbox.png'),fullPage:true});
  await page.getByRole('button', {name: /Close ticket/}).click();
  await page.getByRole('button', {name: 'Confirm close'}).click();
  await expect(page.locator('.conversation')).toContainText('This ticket is closed');
  await page.getByRole('button', {name: 'Close', exact:true}).click();
  await expect(page.locator('.birb-card')).toContainText('0/5');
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

test('installed static PWA shell works offline without ticket data', async ({ page, context }) => {
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected', {timeout: 30_000});
  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await page.reload();
  await expect(page.getByRole('status')).toContainText('Office connected');
  expect(await page.evaluate(() => Boolean(navigator.serviceWorker.controller))).toBeTruthy();
  await context.setOffline(true);
  try {
    await page.reload({waitUntil:'domcontentloaded'});
    await expect(page.getByRole('heading', {name:'Tiny CEO'})).toBeVisible();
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
