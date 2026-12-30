import { test, expect } from '@playwright/test';

test('pause polling in background/offline and back off on failure', async ({page, context}, info) => {
  test.skip(info.project.name !== 'desktop','Scheduler exercised on desktop; normal mobile flow is separate.');
  let snapshots = 0;
  let fail = false;
  await page.route('**/graphql', async route => {
    if (route.request().method() !== 'POST') return route.continue();
    snapshots++;
    if (fail) await route.fulfill({status:503,json:{errors:[{message:'Injected transient outage'}]}});
    else await route.continue();
  });
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  // Headless tabs are not guaranteed to emit visibility changes on focus; simulate the browser event.
  await page.evaluate(() => {
    Object.defineProperty(document,'hidden',{value:true,configurable:true});
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await page.waitForTimeout(300);
  const hidden = snapshots;
  await page.waitForTimeout(1500);
  expect(snapshots).toBe(hidden);
  await page.evaluate(() => {
    Object.defineProperty(document,'hidden',{value:false,configurable:true});
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await expect.poll(()=>snapshots).toBeGreaterThan(hidden);
  await context.setOffline(true);
  await expect(page.getByRole('status')).toContainText('Backend disconnected');
  const offline = snapshots;
  await page.waitForTimeout(1500);
  expect(snapshots).toBe(offline);
  await context.setOffline(false);
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});

  fail = true;
  await expect(page.getByRole('status')).toContainText('Backend disconnected');
  const failed = snapshots;
  await page.waitForTimeout(2500);
  expect(snapshots).toBe(failed); // Backoff > 2.5s instead of another 1s poll.
  fail = false;
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:20_000});
  expect(snapshots).toBeGreaterThan(failed);
});
