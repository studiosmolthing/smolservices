import {test,expect} from '@playwright/test';

// UI-only simulation of owner status changing after an expired session.
// Guest bootstrap and GraphQL calls use the real running backend; no Google login is attempted.
test.use({serviceWorkers:'block'});
test('owner label refreshes on guest reconnect',async({page})=>{
  let refreshed=false, failGraphql=false;
  await page.route('**/api/v1/ceo/status',route=>route.fulfill({json:{
    enabled:true,ceo:!refreshed,publicOfficeAvailable:true
  }}));
  await page.route('**/graphql',route=>failGraphql?route.abort():route.continue());
  await page.goto('/');
  await expect(page.getByText('CEO office · Owner account')).toBeVisible();
  await expect(page.getByRole('button',{name:'Sign out CEO'})).toBeVisible();
  await page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
  const settings=page.getByRole('dialog',{name:'Office settings'});
  await expect(settings.getByRole('button',{name:'Demo',exact:true})).toHaveCount(0);
  await settings.getByRole('button',{name:'Close',exact:true}).click();
  failGraphql=true;
  await expect(page.getByRole('status')).toContainText('Backend disconnected');
  failGraphql=false;refreshed=true;
  await page.getByRole('button',{name:'Reconnect'}).click();
  await expect(page.getByText('Demo office · Your own tiny office')).toBeVisible();
  await expect(page.getByRole('button',{name:'CEO sign in'})).toBeVisible();
  await expect(page.getByRole('button',{name:'Sign out CEO'})).toHaveCount(0);
  await page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
  await expect(settings.getByRole('button',{name:'Demo',exact:true})).toBeVisible();
});

test('OAuth callback never forwards its query as a referrer',async({request})=>{
  const response=await request.get('/api/v1/ceo/callback?state=fake&code=fake',{maxRedirects:0});
  expect(response.headers()['referrer-policy']).toBe('no-referrer');
  expect(response.headers()['x-content-type-options']).toBe('nosniff');
});

test('CEO login remains reachable if guest admission is full',async({page})=>{
  await page.route('**/api/v1/guest-sessions',route=>route.fulfill({status:429,json:{error:'Guest limit'}}));
  await page.route('**/api/v1/ceo/status',route=>route.fulfill({json:{enabled:true,ceo:false,publicOfficeAvailable:false}}));
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Backend disconnected');
  await expect(page.getByRole('button',{name:'CEO sign in'})).toBeVisible();
  await page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
  const settings=page.getByRole('dialog',{name:'Office settings'});
  await settings.getByRole('button',{name:'Demo',exact:true}).click();
  await expect(settings.getByRole('button',{name:'Reset demo office',exact:true})).toBeDisabled();
});
