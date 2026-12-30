import {test,expect} from '@playwright/test';

test('confirmed public reset replaces office and conversation once without touching another visitor',async ({page,browser,context,baseURL})=>{
  const other=await browser.newContext();
  try{
    const visitor=await other.newPage();
    const ready=p=>expect(p.getByRole('status')).toContainText('Office connected',{timeout:30_000});
    const recruit=async(p,name)=>{
      await p.getByRole('button',{name:/Recruit birb/}).click();
      await p.getByPlaceholder('e.g. Lulu').fill(name);
      await p.getByRole('button',{name:/Welcome aboard/}).click();
      await expect(p.locator('.birb-card')).toContainText(name);
    };
    const openDemo=async p=>{
      await p.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
      const modal=p.getByRole('dialog',{name:'Office settings'});
      await modal.getByRole('button',{name:'Demo',exact:true}).click();
      return modal;
    };
    await visitor.goto(new URL('/',baseURL).href);
    await ready(visitor);await recruit(visitor,'Other visitor birb');
    await page.goto('/');await ready(page);await recruit(page,'Reset me');
    await page.getByRole('button',{name:/Ask a birb/}).click();
    const chat=page.getByRole('region',{name:'Ask a Birb'});
    await chat.getByPlaceholder('Your display name').fill('Demo');
    await chat.getByLabel('Demo email').fill('demo@example.test');
    await chat.getByPlaceholder('Seed questions').fill('Before reset');
    await chat.getByPlaceholder('Hi birb!').fill('Old seed question');
    await chat.getByRole('button',{name:'Start chat'}).click();
    await expect(chat).toContainText('Old seed question');
    await chat.getByRole('button',{name:'Close chat window'}).click();
    let settings=await openDemo(page);
    await settings.getByRole('button',{name:'Reset demo office',exact:true}).click();
    await settings.getByRole('button',{name:'Cancel',exact:true}).click();
    await settings.getByRole('button',{name:'Close',exact:true}).click();
    await expect(page.locator('.birb-card')).toContainText('Reset me');
    settings=await openDemo(page);
    await context.setOffline(true);
    await expect(settings.getByText('Reconnect to reset your office.')).toBeVisible();
    await expect(settings.getByRole('button',{name:'Reset demo office',exact:true})).toBeDisabled();
    await context.setOffline(false);
    await expect(page.locator('.connection')).toContainText('Office connected',{timeout:30_000});
    // Reconnection may remount the role-specific settings tab.
    await settings.getByRole('button',{name:'Demo',exact:true}).click();
    await settings.getByRole('button',{name:'Reset demo office',exact:true}).click();
    await Promise.all([page.waitForEvent('framenavigated',frame=>frame===page.mainFrame()),settings.getByRole('button',{name:'Confirm reset',exact:true}).click()]);
    await ready(page);
    await expect(page.locator('.birb-card')).toHaveCount(0);
    await page.getByRole('button',{name:/Ask a birb/}).click();
    await expect(chat.getByPlaceholder('Your display name')).toBeVisible();
    await expect(chat).not.toContainText('Old seed question');
    expect(await page.evaluate(()=>sessionStorage.getItem('tiny-ceo.customer-ticket'))).toBeNull();
    await chat.getByRole('button',{name:'Close chat window'}).click();
    await visitor.reload();await ready(visitor);
    await expect(visitor.locator('.birb-card')).toContainText('Other visitor birb');
    await recruit(page,'Fresh birb');
    settings=await openDemo(page);
    await settings.getByRole('button',{name:'Reset demo office',exact:true}).click();
    await settings.getByRole('button',{name:'Confirm reset',exact:true}).click();
    await expect(page.getByText(/Reset limit reached or the office is busy/).first()).toBeVisible();
    await expect(page.locator('.birb-card')).toContainText('Fresh birb');
  }finally{await other.close();}
});
