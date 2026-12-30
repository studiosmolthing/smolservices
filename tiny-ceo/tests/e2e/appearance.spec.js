import {test,expect} from '@playwright/test';

test('real office appearance persists; unsaved preview and offline fallback are distinct',async ({page,context},info)=>{
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  const html=page.locator('html');
  const accent=()=>html.evaluate(element=>getComputedStyle(element).getPropertyValue('--primary').trim().toUpperCase());
  const openAppearance=async()=>{
    await page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
    const settings=page.getByRole('dialog',{name:'Office settings'});
    await settings.getByRole('button',{name:'Appearance',exact:true}).click();
    return settings;
  };
  const close=dialog=>dialog.getByRole('button',{name:'Close',exact:true}).click();

  await expect(html).toHaveAttribute('data-theme','light');
  let settings=await openAppearance();
  await settings.getByRole('button',{name:'Dark',exact:true}).click();
  await settings.getByRole('button',{name:'Pastel peach',exact:true}).click();
  await expect(html).toHaveAttribute('data-theme','dark');
  await expect.poll(accent).toBe('#E5BCA5');
  await expect(settings.getByText('Preview only · not saved yet.')).toBeVisible();
  // Closing without Apply returns to exactly the server appearance.
  await close(settings);
  await expect(html).toHaveAttribute('data-theme','light');
  await expect.poll(accent).toBe('#526F87');

  settings=await openAppearance();
  await settings.getByRole('button',{name:'Bright',exact:true}).click();
  await settings.getByLabel('Accent hex code').fill('#BAD');
  await expect(settings.getByRole('button',{name:'Apply appearance'})).toBeDisabled();
  await settings.getByLabel('Accent hex code').fill('#A9C5DB');
  await settings.getByRole('button',{name:'Apply appearance'}).click();
  await expect(settings.getByText('Appearance saved to your office.')).toBeVisible();
  await close(settings);
  await page.reload();
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  await expect(html).toHaveAttribute('data-theme','bright');
  await expect.poll(accent).toBe('#A9C5DB');

  // The header toggle persists only the theme, not a different accent.
  await page.getByRole('button',{name:'Switch to dark mode'}).click();
  await expect(html).toHaveAttribute('data-theme','dark');
  await expect.poll(accent).toBe('#A9C5DB');
  await info.attach('saved-dark-office-appearance',{body:await page.screenshot(),contentType:'image/png'});

  // Actual browser network loss, no fake API. Device-only fallback is clear.
  await context.setOffline(true);
  await expect(page.getByRole('status')).toContainText('Backend disconnected');
  settings=await openAppearance();
  await settings.getByRole('button',{name:'Light',exact:true}).click();
  await settings.getByRole('button',{name:'Rose',exact:true}).click();
  await settings.getByRole('button',{name:'Use on this device'}).click();
  await expect(settings.getByText('Appearance applied on this device only.')).toBeVisible();
  await close(settings);
  await expect(html).toHaveAttribute('data-theme','light');
  await expect.poll(accent).toBe('#986878');
  await context.setOffline(false);
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  await expect(html).toHaveAttribute('data-theme','dark');
  await expect.poll(accent).toBe('#A9C5DB');
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true);
});
