import {test,expect} from '@playwright/test';

const key='tiny-ceo.customer-ticket';
const ready=page=>expect(page.locator('.connection')).toContainText('Office connected',{timeout:30_000});
const chat=page=>page.getByRole('region',{name:'Ask a Birb'});
const openChat=page=>page.getByRole('button',{name:/Ask a birb/}).click();
const graphql=route=>{
  try{return route.request().postDataJSON()?.query||'';}catch{return '';}
};

test('lost response and reload recover only the current customer ticket',async ({page,browser,baseURL})=>{
  await page.goto('/');await ready(page);
  await openChat(page);
  const panel=chat(page);
  await panel.getByPlaceholder('Your display name').fill('Demo');
  await panel.getByLabel('Demo email').fill('demo@example.test');
  await panel.getByPlaceholder('Seed questions').fill('Recovery check');
  await panel.getByPlaceholder('Hi birb!').fill('Please recover my seeds.');

  // Commit the real mutation, but drop its response before it reaches the frontend.
  let dropped=false;
  await page.route('**/graphql',async route=>{
    if(!dropped&&graphql(route).includes('createTicket(')){
      dropped=true;
      const response=await route.fetch();
      expect((await response.json()).data.createTicket.id).toBeTruthy();
      await route.abort('failed');return;
    }
    await route.continue();
  });
  await panel.getByRole('button',{name:'Start chat'}).click();
  await expect(panel.getByText('Please recover my seeds.',{exact:true})).toBeVisible({timeout:30_000});
  expect(dropped).toBe(true);
  const id=await page.evaluate(key=>sessionStorage.getItem(key),key);
  expect(id).toMatch(/^[0-9a-f-]{36}$/);
  await page.unroute('**/graphql');

  // A transient read failure must not discard the pointer or display private content.
  await page.reload();await ready(page);
  let failed=false;
  await page.route('**/graphql',async route=>{
    if(!failed&&graphql(route).includes('customerTicket(')){failed=true;await route.abort('failed');return;}
    await route.continue();
  });
  await openChat(page);
  await expect(panel.getByText('Could not restore your request. Try again.')).toBeVisible();
  await expect(panel).not.toContainText('Please recover my seeds.');
  expect(await page.evaluate(key=>sessionStorage.getItem(key),key)).toBe(id);
  await panel.getByRole('button',{name:'Retry restore'}).click();
  await expect(panel.getByText('Please recover my seeds.',{exact:true})).toBeVisible();
  expect(failed).toBe(true);
  await page.unroute('**/graphql');

  // A UUID is not a credential: another valid guest/customer session cannot recover it.
  const outsider=await browser.newContext();
  try{
    const visitor=await outsider.newPage();
    await visitor.goto(new URL('/',baseURL).href);await ready(visitor);
    const status=await visitor.evaluate(async()=> (await fetch('/api/v1/customer-sessions',{
      method:'POST',credentials:'same-origin',headers:{'Content-Type':'application/json','X-Tiny-Request':'1'},body:'{}'
    })).status);
    expect(status).toBeGreaterThanOrEqual(200);expect(status).toBeLessThan(300);
    await visitor.evaluate(({key,id})=>sessionStorage.setItem(key,id),{key,id});
    await visitor.reload();await ready(visitor);await openChat(visitor);
    const outside=chat(visitor);
    await expect(outside.getByText('No saved request was found yet. It may still be processing.')).toBeVisible();
    await expect(outside).not.toContainText('Please recover my seeds.');
    await outside.getByRole('button',{name:'Start a new request'}).click();
    await expect(outside.getByText(/Starting a different request could create a duplicate/)).toBeVisible();
    expect(await visitor.evaluate(key=>sessionStorage.getItem(key),key)).toBe(id);
    await outside.getByRole('button',{name:'Confirm start new'}).click();
    await expect(outside.getByPlaceholder('Your display name')).toBeVisible();
    expect(await visitor.evaluate(key=>sessionStorage.getItem(key),key)).toBeNull();
  }finally{await outsider.close();}

  await panel.getByRole('button',{name:'End chat',exact:true}).click();
  await panel.getByRole('button',{name:'Confirm end chat'}).click();
  await expect(panel.getByText('Thanks for visiting! Your ticket has been closed.')).toBeVisible();
  await panel.getByRole('button',{name:'Start a new request'}).click();
  expect(await page.evaluate(key=>sessionStorage.getItem(key),key)).toBeNull();
});


test('an uncertain send never resubmits and requires explicit confirmation to start new',async ({page})=>{
  await page.goto('/');await ready(page);await openChat(page);
  const panel=chat(page);
  await panel.getByPlaceholder('Your display name').fill('Demo');
  await panel.getByLabel('Demo email').fill('demo@example.test');
  await panel.getByPlaceholder('Seed questions').fill('Uncertain send');
  await panel.getByPlaceholder('Hi birb!').fill('A single request, please.');
  let originalId, attempts=0,customerBootstraps=0;
  await page.route('**/api/v1/customer-sessions',async route=>{customerBootstraps++;await route.continue();});
  await page.route('**/graphql',async route=>{
    if(graphql(route).includes('createTicket(')){
      attempts++;
      originalId=route.request().postDataJSON().variables.ticketId;
      await route.abort('failed');return;
    }
    await route.continue();
  });
  await panel.getByRole('button',{name:'Start chat'}).click();
  await expect(panel.getByText('No saved request was found yet. It may still be processing.')).toBeVisible();
  expect(await page.evaluate(key=>sessionStorage.getItem(key),key)).toBe(originalId);
  await panel.getByRole('button',{name:'Retry restore'}).click();
  await expect(panel.getByText('No saved request was found yet. It may still be processing.')).toBeVisible();
  expect(attempts).toBe(1);expect(customerBootstraps).toBe(1);
  await panel.getByRole('button',{name:'Start a new request'}).click();
  await expect(panel.getByText(/Starting a different request could create a duplicate/)).toBeVisible();
  await panel.getByRole('button',{name:'Cancel',exact:true}).click();
  expect(await page.evaluate(key=>sessionStorage.getItem(key),key)).toBe(originalId);
  expect(attempts).toBe(1);
  await panel.getByRole('button',{name:'Start a new request'}).click();
  await panel.getByRole('button',{name:'Confirm start new'}).click();
  await expect(panel.getByPlaceholder('Your display name')).toHaveValue('');
  await expect(panel.getByPlaceholder('Hi birb!')).toHaveValue('');
  expect(await page.evaluate(key=>sessionStorage.getItem(key),key)).toBeNull();
  expect(attempts).toBe(1);expect(customerBootstraps).toBe(1);
});
