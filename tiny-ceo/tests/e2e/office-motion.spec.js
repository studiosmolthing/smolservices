import {test,expect} from '@playwright/test';

test('real capsule, workstation and cosmetic office controls',async ({page},info)=>{
  // Mobile uses reduced motion; desktop exercises the original reveal animation.
  await page.emulateMedia({reducedMotion:info.project.name==='mobile'?'reduce':'no-preference'});
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  const canvas=page.locator('.office-canvas canvas');
  await expect(canvas).toBeVisible();
  // A visible canvas can precede Phaser's scene.create; wait for its real ready signal.
  const activities=page.getByText('Play with the office',{exact:true});
  await activities.click();
  await expect(page.getByRole('button',{name:'☕ Coffee',exact:true})).toBeEnabled();
  await activities.click();
  await page.getByRole('button',{name:'Fit office'}).click();
  const clickTile=async(x,y)=>{
    const box=await canvas.boundingBox();
    if(!box)throw new Error('Office map is not rendered.');
    await canvas.click({position:{x:box.width*x/40,y:box.height*y/30}});
  };
  // HQ capsule occupies tiles (11,26)-(13,28) in the approved room blueprint.
  // No birb is created simply by clicking the capsule.
  await clickTile(12,27);
  const recruit=page.getByRole('dialog',{name:'Recruit a birb'});
  await expect(recruit).toBeVisible();
  await expect(page.locator('.birb-card')).toHaveCount(0);
  await recruit.getByRole('button',{name:'cockatiel Butter yellow'}).click();
  await recruit.getByLabel('Name',{exact:true}).fill('Motion Birb');
  await recruit.getByRole('button',{name:'✦ Welcome aboard'}).click();
  await expect(page.locator('.birb-card').filter({hasText:'Motion Birb'})).toBeVisible();
  await expect(page.getByTestId('office-notice')).toContainText('Welcome, Motion Birb!');
  // The notice/reveal occurs only after the server accepted this actual birb.
  await info.attach('recruitment-reveal',{body:await page.screenshot(),contentType:'image/png'});

  // The first database-reserved desk is HQ Desk 1. Its monitor is at (13,5.5).
  // The workstation click relies on the current server-reported occupant, not a mock.
  if(info.project.name==='desktop'){
    const root=page.locator('#root');
    await root.evaluate(el=>{el.scrollTop=el.scrollHeight;});
    await expect.poll(()=>root.evaluate(el=>el.scrollTop)).toBeGreaterThan(0);
  }
  await clickTile(13,5.5);
  const inbox=page.getByRole('dialog',{name:'Motion Birb’s inbox'});
  await expect(inbox).toBeVisible({timeout:10_000});
  await inbox.getByRole('button',{name:'Close',exact:true}).click();
  // Keyboard and accurate touch alternatives share the same cosmetic handlers.
  await page.getByText('Play with the office',{exact:true}).click();
  await page.getByRole('button',{name:'☕ Coffee',exact:true}).click();
  await expect(page.getByTestId('office-notice')).toContainText('Coffee is brewing!');
  await page.getByRole('button',{name:'🥊 Boxing',exact:true}).click();
  await expect(page.getByTestId('office-notice')).toContainText('Boxing bag sway!');
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true);
  await info.attach('cozy-office',{body:await page.screenshot(),contentType:'image/png'});
});
