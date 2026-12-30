import { test, expect } from '@playwright/test';

test('virtual laptop and desk controls preserve availability', async ({page}) => {
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected', {timeout:30_000});
  await page.getByRole('button',{name:/Recruit birb/}).click();
  await page.getByPlaceholder('e.g. Lulu').fill('Lulu');
  await page.getByRole('button',{name:/Welcome aboard/}).click();
  const bird=page.locator('.birb-card');
  await expect(bird).toContainText('Lulu');
  await bird.getByRole('button',{name:'Online',exact:true}).click();
  await expect(page.locator('.online-count')).toContainText('1 online');
  await bird.getByRole('button',{name:'Close laptop for Lulu'}).click();
  await expect(bird).toContainText('Laptop closed · disconnected');
  await expect(bird.locator('.status')).toHaveText('Online');
  await bird.getByRole('button',{name:'Walk away for Lulu'}).click();
  await expect(bird).toContainText('Away from desk · idle');
  await bird.getByRole('button',{name:'Open laptop for Lulu'}).click();
  await expect(bird).toContainText('Laptop open');
  await bird.getByRole('button',{name:'Return to desk for Lulu'}).click();
  await expect(bird).toContainText('At desk');
  await expect(bird.locator('.status')).toHaveText('Online');
});
