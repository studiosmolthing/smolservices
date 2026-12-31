import {test,expect} from '@playwright/test';

test('real custom states, Offline fallback and team policy persistence',async ({page},info)=>{
  test.setTimeout(90_000);
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  await page.getByRole('button',{name:'✦ Recruit birb'}).click();
  const recruit=page.getByRole('dialog',{name:'Recruit a birb'});
  await recruit.getByRole('button',{name:'cockatiel Butter yellow'}).click();
  await recruit.getByLabel('Name',{exact:true}).fill('Settings Birb');
  await recruit.getByRole('button',{name:'✦ Welcome aboard'}).click();
  const bird=page.locator('.birb-card').filter({hasText:'Settings Birb'});
  await expect(bird).toBeVisible();

  const openSettings=()=>page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
  const settings=page.getByRole('dialog',{name:'Office settings'});
  await openSettings();
  const rows=settings.getByRole('listitem');
  await expect(rows).toHaveCount(3);
  for(const [i,state] of ['Online','Away','Offline'].entries())
    await expect(rows.nth(i).getByText(state,{exact:true})).toBeVisible();

  // All requests are real; no page.route, seed bypass or fixture is used.
  await settings.getByRole('button',{name:'+ Add custom state'}).click();
  await settings.getByLabel('State name').fill('Sleeping');
  await expect(settings.getByRole('checkbox',{name:'Chat',exact:false})).not.toBeChecked();
  await expect(settings.getByRole('checkbox',{name:'Email',exact:false})).toBeChecked();
  await settings.getByRole('button',{name:'Choose destination: Sofa'}).click();
  await page.getByRole('dialog',{name:'Choose a destination'}).getByRole('button',{name:'Sofa',exact:false}).click();
  // Closing the nested destination dialog must not forward the click to a birb beneath it.
  await expect(page.getByRole('dialog',{name:'Settings Birb’s inbox'})).toHaveCount(0);
  await settings.getByRole('button',{name:'Save state'}).click();
  await expect(rows).toHaveCount(4);
  await expect(rows.nth(3).getByText('Sleeping',{exact:true})).toBeVisible();
  await info.attach('custom-state-settings',{body:await page.screenshot(),contentType:'image/png'});
  await settings.getByRole('button',{name:'Close',exact:true}).click();

  await bird.getByRole('button',{name:'Sleeping',exact:true}).click();
  await expect(bird.getByRole('button',{name:'Sleeping',exact:true})).toHaveAttribute('aria-pressed','true');

  await openSettings();
  await settings.getByRole('button',{name:'Delete Sleeping'}).click();
  await expect(settings.getByText('Birbs and timeout rules using this state fall back to Offline.')).toBeVisible();
  await settings.getByRole('button',{name:'Delete state'}).click();
  await expect(rows).toHaveCount(3);
  await settings.getByRole('button',{name:'Close',exact:true}).click();
  await expect(bird.getByRole('button',{name:'Offline',exact:true})).toHaveAttribute('aria-pressed','true');
  await expect(bird.getByRole('button',{name:'Sleeping',exact:true})).toHaveCount(0);

  await openSettings();
  await settings.getByRole('button',{name:'Team & timeouts'}).click();
  await settings.getByLabel('Chat ticket limit',{exact:false}).fill('3');
  await settings.getByLabel('Email ticket limit',{exact:false}).fill('4');
  await settings.getByLabel('Idle timeout (seconds)',{exact:false}).fill('60');
  await settings.getByLabel('Disconnect timeout (seconds)',{exact:false}).fill('0');
  await settings.getByRole('button',{name:'Save team settings'}).click();
  await expect(settings.getByRole('button',{name:'Save team settings'})).toBeDisabled();
  await settings.getByRole('button',{name:'Close',exact:true}).click();
  // Roster capacities and a newly mounted settings form reflect the server snapshot.
  await expect(bird.getByText('0/3',{exact:true})).toBeVisible();
  await expect(bird.getByText('0/4',{exact:true})).toBeVisible();
  await openSettings();
  await settings.getByRole('button',{name:'Team & timeouts'}).click();
  await expect(settings.getByLabel('Chat ticket limit',{exact:false})).toHaveValue('3');
  await expect(settings.getByLabel('Email ticket limit',{exact:false})).toHaveValue('4');
  await expect(settings.getByLabel('Idle timeout (seconds)',{exact:false})).toHaveValue('60');
  await expect(settings.getByLabel('Disconnect timeout (seconds)',{exact:false})).toHaveValue('0');
  await expect(settings.getByText('Disabled',{exact:true})).toBeVisible();
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true);
  await info.attach('team-timeouts-settings',{body:await page.screenshot(),contentType:'image/png'});
});
