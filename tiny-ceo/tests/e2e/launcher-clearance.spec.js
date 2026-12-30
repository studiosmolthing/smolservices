import {test,expect} from '@playwright/test';

test('fixed Ask a birb launcher leaves capacity and office controls reachable',async ({page},info)=>{
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  await page.getByRole('button',{name:/Recruit birb/}).click();
  await page.getByPlaceholder('e.g. Lulu').fill('Dock test birb');
  await page.getByRole('button',{name:/Welcome aboard/}).click();
  await expect(page.locator('.birb-card')).toContainText('Dock test birb');
  const launcher=page.getByRole('button',{name:/Ask a birb/});
  const capacity=page.locator('.birb-card').locator('.capacity');
  await capacity.scrollIntoViewIfNeeded();
  await expect.poll(()=>capacity.evaluate(element=>{
    const r=element.getBoundingClientRect(),root=document.getElementById('root').getBoundingClientRect();
    const launch=document.querySelector('.chat-launcher').getBoundingClientRect();
    // The capacity is inside the scrolling viewport, wholly above the fixed dock.
    const hit=document.elementFromPoint(r.left+r.width/2,r.top+r.height/2);
    return r.top>=root.top && r.bottom<=root.bottom+1 && root.bottom<launch.top && element.contains(hit);
  })).toBe(true);
  await expect(launcher).toBeVisible();
  await page.locator('.birb-card').getByRole('button',{name:'Manage Dock test birb'}).click();
  await expect(page.getByRole('dialog')).toBeVisible();
  await page.getByRole('dialog').getByRole('button',{name:'Close',exact:true}).click();
  await launcher.click();
  await expect(page.getByRole('region',{name:'Ask a Birb'})).toBeVisible();
  await page.getByRole('button',{name:'Close chat window'}).click();
  await info.attach('launcher-clearance',{body:await page.screenshot(),contentType:'image/png'});
});
