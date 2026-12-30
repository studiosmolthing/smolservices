import {test,expect} from '@playwright/test';

async function office(page){
  await page.goto('/');
  await expect(page.getByRole('status')).toContainText('Office connected',{timeout:30_000});
  const recruit=async(name)=>{
    await page.getByRole('button',{name:'✦ Recruit birb'}).click();
    const dialog=page.getByRole('dialog',{name:'Recruit a birb'});
    await dialog.getByRole('button',{name:'cockatiel Butter yellow'}).click();
    await dialog.getByLabel('Name',{exact:true}).fill(name);
    await dialog.getByRole('button',{name:'✦ Welcome aboard'}).click();
    const bird=page.locator('.birb-card').filter({hasText:name});
    await expect(bird).toBeVisible();
    return bird;
  };
  const chat=page.getByRole('region',{name:'Ask a Birb'});
  const showChat=()=>page.getByRole('button',{name:'Ask a birb',exact:false}).first().click();
  const hideChat=()=>chat.getByRole('button',{name:'Close chat window'}).click();
  const createChat=async(subject,message)=>{
    await chat.getByRole('button',{name:'💬 Chat'}).click();
    await chat.getByLabel('Name',{exact:true}).fill('Demo Visitor');
    await chat.getByLabel('Subject').fill(subject);
    await chat.getByLabel('Message',{exact:true}).fill(message);
    await chat.getByRole('button',{name:'Start chat'}).click();
    await expect(chat.getByRole('button',{name:'End chat',exact:true})).toBeVisible({timeout:30_000});
  };
  const openInbox=()=>page.locator('.nav-actions').getByRole('button',{name:'Inbox',exact:false}).click();
  const inbox=page.getByRole('dialog',{name:'Office inbox'});
  const selectTicket=(subject)=>inbox.getByRole('navigation',{name:'Tickets'}).getByRole('button',{name:subject,exact:false}).click();
  const closeInbox=()=>inbox.getByRole('button',{name:'Close',exact:true}).click();

  return {recruit,chat,showChat,hideChat,createChat,openInbox,inbox,selectTicket,closeInbox};
}

test('real birb profile, customer follow-up and chat conversion',async ({page},info)=>{
  test.setTimeout(150_000);
  const {recruit,chat,showChat,hideChat,createChat,openInbox,inbox,selectTicket,closeInbox}=await office(page);

  let bird=await recruit('Lifecycle Lulu');
  await bird.getByRole('button',{name:'Manage Lifecycle Lulu'}).click();
  const profile=page.getByRole('dialog',{name:'Manage Lifecycle Lulu'});
  await profile.getByLabel('Name',{exact:true}).fill('Lifecycle Coco');
  await profile.getByRole('button',{name:'cockatiel Pearl grey'}).click();
  await profile.getByRole('button',{name:'Save profile'}).click();
  bird=page.locator('.birb-card').filter({hasText:'Lifecycle Coco'});
  await expect(bird).toBeVisible();
  await bird.getByRole('button',{name:'Online',exact:true}).click();
  await expect(bird.getByRole('button',{name:'Online',exact:true})).toHaveAttribute('aria-pressed','true');

  // End Chat defaults to CLOSE. A real follow-up on a Pending ticket reopens it.
  await showChat();
  await createChat('Lifecycle follow-up','May I have some seeds?');
  await expect(chat.getByText('A birb is checking your ticket…')).toBeVisible({timeout:30_000});
  await hideChat();
  await openInbox();
  await selectTicket('Lifecycle follow-up');
  await inbox.getByRole('button',{name:'✓ Accept ticket'}).click();
  await inbox.getByLabel('Reply as Lifecycle Coco').fill('Of course, here are some seeds.');
  await inbox.getByRole('button',{name:'Send reply'}).click();
  await expect(inbox.getByText('Of course, here are some seeds.',{exact:true})).toBeVisible();
  await inbox.getByRole('button',{name:'Pending',exact:true}).click();
  await expect(inbox.getByRole('button',{name:'Pending',exact:true})).toHaveAttribute('aria-pressed','true');
  await closeInbox();

  await showChat();
  await chat.getByLabel('Your reply').fill('Thank you! One more, please.');
  await chat.getByRole('button',{name:'Send follow-up'}).click();
  await expect(chat.getByText('Thank you! One more, please.',{exact:true})).toBeVisible();
  await expect(chat.getByText('Open',{exact:true})).toBeVisible();
  await chat.getByRole('button',{name:'End chat',exact:true}).click();
  await chat.getByRole('button',{name:'Confirm end chat'}).click();
  await expect(chat.getByText('Thanks for visiting! Your ticket has been closed.')).toBeVisible();
  await hideChat();

  // Enable real conversion policy, then End Chat should keep the ticket as email.
  await page.locator('.nav-actions').getByRole('button',{name:'Settings',exact:false}).click();
  const settings=page.getByRole('dialog',{name:'Office settings'});
  await settings.getByRole('button',{name:'Team & timeouts'}).click();
  await settings.getByRole('checkbox',{name:'Allow chat-to-email conversion'}).check();
  await settings.getByLabel('When a customer ends chat').selectOption('CONVERT');
  await settings.getByRole('button',{name:'Save team settings'}).click();
  await expect(settings.getByRole('button',{name:'Save team settings'})).toBeDisabled();
  await settings.getByRole('button',{name:'Close',exact:true}).click();

  await showChat();
  await chat.getByRole('button',{name:'Start a new request'}).click();
  await createChat('Lifecycle end conversion','Please keep this conversation by email.');
  await expect(chat.getByText('A birb is checking your ticket…')).toBeVisible({timeout:30_000});
  await chat.getByRole('button',{name:'End chat',exact:true}).click();
  await expect(chat.getByText('End the live chat and continue this ticket as email?')).toBeVisible();
  await chat.getByRole('button',{name:'Confirm end chat'}).click();
  await expect(chat.getByText('✉ Email',{exact:true})).toBeVisible();
  await expect(chat.getByText('Please keep this conversation by email.',{exact:true})).toBeVisible();

  // Create a fresh chat and manually convert it in the real office inbox.
  await chat.getByRole('button',{name:'Start a new request'}).click();
  await createChat('Lifecycle manual conversion','This can be an email too.');
  await expect(chat.getByText('A birb is checking your ticket…')).toBeVisible({timeout:30_000});
  await hideChat();
  await openInbox();
  await selectTicket('Lifecycle manual conversion');
  await inbox.getByRole('button',{name:'✉ Convert to email'}).click();
  await inbox.getByRole('button',{name:'Confirm conversion'}).click();
  await expect(inbox.locator('.conversation').getByText('✉ Email',{exact:true})).toBeVisible();
  await expect(inbox.getByText('New ticket offered to Lifecycle Coco')).toBeVisible({timeout:30_000});
  await inbox.getByRole('button',{name:'✓ Close ticket'}).click();
  await inbox.getByRole('button',{name:'Confirm close'}).click();
  await expect(inbox.getByText('✓ This ticket is closed.')).toBeVisible();
  await closeInbox();

  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true);
  await info.attach('customer-lifecycle',{body:await page.screenshot(),contentType:'image/png'});
});

test('real birb removal transfers work and preserves history',async ({page},info)=>{
  test.setTimeout(120_000);
  const {recruit,chat,showChat,hideChat,createChat,openInbox,inbox,selectTicket,closeInbox}=await office(page);
  const bird=await recruit('Lifecycle Coco');
  await bird.getByRole('button',{name:'Online',exact:true}).click();
  await expect(bird.getByRole('button',{name:'Online',exact:true})).toHaveAttribute('aria-pressed','true');

  // Birb removal releases active work. Preserve the old sender and transfer
  // the same ticket to a second online birb instead of deleting the message.
  await showChat();
  await createChat('Lifecycle transfer','Will someone help after a birb leaves?');
  await expect(chat.getByText('A birb is checking your ticket…')).toBeVisible({timeout:30_000});
  await hideChat();
  await openInbox();
  await selectTicket('Lifecycle transfer');
  await inbox.getByRole('button',{name:'✓ Accept ticket'}).click();
  await inbox.getByLabel('Reply as Lifecycle Coco').fill('I helped before leaving.');
  await inbox.getByRole('button',{name:'Send reply'}).click();
  await expect(inbox.getByText('I helped before leaving.',{exact:true})).toBeVisible();
  await closeInbox();

  const backup=await recruit('Lifecycle Backup');
  await backup.getByRole('button',{name:'Online',exact:true}).click();
  await expect(backup.getByRole('button',{name:'Online',exact:true})).toHaveAttribute('aria-pressed','true');
  await bird.getByRole('button',{name:'Manage Lifecycle Coco'}).click();
  const remove=page.getByRole('dialog',{name:'Manage Lifecycle Coco'});
  await remove.getByRole('button',{name:'Remove birb'}).click();
  await expect(remove.getByText('This cannot be undone.')).toBeVisible();
  await remove.getByRole('button',{name:'Yes, remove Lifecycle Coco'}).click();
  await expect(bird).toHaveCount(0);
  await openInbox();
  await selectTicket('Lifecycle transfer');
  await expect(inbox.getByText('New ticket offered to Lifecycle Backup')).toBeVisible({timeout:30_000});
  await inbox.getByRole('button',{name:'✓ Accept ticket'}).click();
  await expect(inbox.getByLabel('Reply as Lifecycle Backup')).toBeVisible();
  const historical=inbox.locator('.message').filter({hasText:'I helped before leaving.'});
  await expect(historical.getByText('Lifecycle Coco',{exact:true})).toBeVisible();
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true);
  await info.attach('transferred-ticket-history',{body:await page.screenshot(),contentType:'image/png'});
});
