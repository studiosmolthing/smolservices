"""Browser smoke test with isolated GraphQL fixtures. Run from office-app.
Real backend integration is tested separately; no fixtures are shipped in the app.
"""
from functools import partial
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from threading import Thread
from playwright.sync_api import sync_playwright, expect
from pathlib import Path
import uuid
class Handler(SimpleHTTPRequestHandler):
 def log_message(self,*_): pass
 def do_POST(self):
  self.send_response(503); self.end_headers()
srv=ThreadingHTTPServer(('127.0.0.1',0), partial(Handler,directory=str(Path.cwd()/'dist')))
Thread(target=srv.serve_forever,daemon=True).start()
url=f'http://127.0.0.1:{srv.server_port}'
out=Path('test-results');out.mkdir(exist_ok=True)
with sync_playwright() as p:
 browser=p.chromium.launch(args=['--no-sandbox','--disable-dev-shm-usage','--disable-gpu','--use-gl=angle','--use-angle=swiftshader'])
 offline=browser.new_page(viewport={'width':1280,'height':900})
 offline.goto(url)
 expect(offline.get_by_text('Backend disconnected',exact=False)).to_be_visible(timeout=20000)
 expect(offline.get_by_role('button',name='✦ Recruit birb')).to_be_disabled()
 offline.screenshot(path=str(out/'frontend-backend-offline.png'),full_page=True)
 offline.close()
 birbs=[]; tickets=[]; seen=[]
 states=[
  {'id':'core-online','name':'ONLINE','colour':'#3A853C','core':True,'chatEligible':True,'emailEligible':True,'destination':'DESK','version':'1'},
  {'id':'core-away','name':'AWAY','colour':'#B57B16','core':True,'chatEligible':False,'emailEligible':True,'destination':'COFFEE','version':'1'},
  {'id':'core-offline','name':'OFFLINE','colour':'#76818A','core':True,'chatEligible':False,'emailEligible':False,'destination':'SOFA','version':'1'},
 ]
 policies={'chatLimit':5,'emailLimit':5,'idleSeconds':600,'disconnectSeconds':30,'idleStateId':'core-away','disconnectStateId':'core-offline','convertEnabled':False,'endChatMode':'CLOSE','version':'1'}
 appearance={'theme':'LIGHT','accentColor':'#526F87','version':'1'}
 settings={'states':states,'policies':policies,'appearance':appearance}
 page=browser.new_page(viewport={'width':1440,'height':1000},service_workers='block')
 errors=[]
 page.on('pageerror',lambda e:errors.append(str(e)))
 def get_ticket(v):return next(t for t in tickets if t['id']==v['ticketId'])
 def get_birb(id):return next((b for b in birbs if b['id']==id),None)
 def bump(row):row['version']=str(int(row['version'])+1)
 def release(t):
  birb=get_birb(t['birbId'] or t['offeredBirbId'])
  if birb:
   field='chatUsed' if t['channel']=='CHAT' else 'emailUsed'
   birb[field]=max(0,birb[field]-1)
 def convert(t):
  release(t);t.update(channel='EMAIL',chatActive=False,assigneeName='',birbId='',offerId='',offeredBirbId='',routingPhase='QUEUED',status='NEW' if t['status']=='NEW' else 'OPEN');bump(t)
 def handle(route):
  r=route.request
  if r.method!='POST':
   route.continue_();return
  assert r.headers.get('x-tiny-request')=='1',r.headers
  if r.url.endswith('/guest-sessions') or r.url.endswith('/customer-sessions'):
   seen.append(r.url.rsplit('/',1)[-1]);route.fulfill(status=200,json={});return
  body=r.post_data_json; q=body['query']; v=body.get('variables',{})
  if 'query' in q and 'office {' in q:
   route.fulfill(status=200,json={'data':{'office':{'birbs':birbs,'tickets':tickets,'settings':settings}}});return
  if 'recruitBirb(' in q:
   seen.append('recruitBirb')
   b={'id':v['birbId'],'name':v['name'],'species':v['species'],'colour':v['colour'],'state':'OFFLINE','connected':True,'atDesk':True,'room':'Headquarters','x':13,'y':7,'version':'1','chatUsed':0,'emailUsed':0,'chatMax':policies['chatLimit'],'emailMax':policies['emailLimit']}
   birbs.append(b);key='recruitBirb';data=b
  elif 'editBirb(' in q:
   seen.append('editBirb');b=get_birb(v['birbId']);assert v['version']==b['version']
   b.update(name=v['name'],species=v['species'],colour=v['colour']);bump(b);key='editBirb';data=b
  elif 'removeBirb(' in q:
   seen.append('removeBirb');b=get_birb(v['birbId']);assert v['version']==b['version']
   for t in tickets:
    if t['status']!='CLOSED' and b['id'] in (t['birbId'],t['offeredBirbId']):
     t.update(birbId='',assigneeName='',offerId='',offeredBirbId='',routingPhase='QUEUED' if t['chatActive'] or t['channel']=='EMAIL' else 'NONE');bump(t)
   bump(b);data={'id':b['id'],'version':b['version']};birbs.remove(b);key='removeBirb'
  elif 'changeBirbState(' in q:
   seen.append('changeBirbState');assert v['state'] in [s['name'] for s in states]
   b=next(b for b in birbs if b['id']==v['birbId']);b.update(state=v['state'],version=str(int(b['version'])+1));key='changeBirbState';data=b
  elif 'setLaptopConnection(' in q:
   seen.append('setLaptopConnection');b=next(b for b in birbs if b['id']==v['birbId'])
   assert v['version']==b['version']
   b.update(connected=v['connected'],version=str(int(b['version'])+1));key='setLaptopConnection';data=b
  elif 'setAtDesk(' in q:
   seen.append('setAtDesk');b=next(b for b in birbs if b['id']==v['birbId'])
   assert v['version']==b['version']
   x,y=(13,7) if v['atDesk'] else (4,6)
   b.update(atDesk=v['atDesk'],x=x,y=y,version=str(int(b['version'])+1));key='setAtDesk';data=b
  elif 'createState(' in q:
   seen.append('createState')
   data={'id':v['stateId'],'name':v['name'].strip().upper().replace(' ','_'),'colour':v['colour'],'core':False,'chatEligible':v['chatEligible'],'emailEligible':v['emailEligible'],'destination':v['destination'],'version':'1'}
   states.append(data);key='createState'
  elif 'updateState(' in q:
   seen.append('updateState');data=next(s for s in states if s['id']==v['stateId'])
   assert not data['core'] and data['version']==v['version']
   data.update(name=v['name'].strip().upper().replace(' ','_'),colour=v['colour'],chatEligible=v['chatEligible'],emailEligible=v['emailEligible'],destination=v['destination'],version=str(int(data['version'])+1));key='updateState'
  elif 'deleteState(' in q:
   seen.append('deleteState');state=next(s for s in states if s['id']==v['stateId'])
   assert not state['core'] and state['version']==v['version']
   for birb in birbs:
    if birb['state']==state['name']:birb.update(state='OFFLINE',version=str(int(birb['version'])+1))
   states.remove(state);key='deleteState';data=settings
  elif 'updateAppearance(' in q:
   seen.append('updateAppearance');assert v['version']==appearance['version']
   appearance.update(theme=v['theme'],accentColor=v['accentColor'].upper());bump(appearance)
   key='updateAppearance';data=appearance
  elif 'updatePolicies(' in q:
   seen.append('updatePolicies');assert v['version']==policies['version']
   policies.update(v);policies['version']=str(int(policies['version'])+1)
   for birb in birbs:birb.update(chatMax=policies['chatLimit'],emailMax=policies['emailLimit'])
   key='updatePolicies';data=policies
  elif 'createTicket(' in q:
   seen.append('createTicket');assert v['customerEmail'].endswith('.test')
   b=birbs[0] if birbs else None
   if b:b['chatUsed' if v['channel']=='CHAT' else 'emailUsed']+=1
   t={'id':v['ticketId'],'channel':v['channel'],'chatActive':v['channel']=='CHAT','retryPaused':False,'status':'NEW','routingPhase':'OFFERED' if b else 'QUEUED','subject':v['subject'],'birbId':'','assigneeName':'','offerId':str(uuid.uuid4()) if b else '', 'offeredBirbId':b['id'] if b else '', 'version':'2','messages':[{'id':v['firstMessageId'],'sender':'CUSTOMER','senderName':v['customerName'],'body':v['message']}]}
   tickets.append(t);key='createTicket';data=t
  elif 'acceptOffer(' in q:
   seen.append('acceptOffer');t=get_ticket(v);assert v['offerId']==t['offerId']
   t.update(status='OPEN',routingPhase='ASSIGNED',birbId=t['offeredBirbId'],assigneeName=get_birb(t['offeredBirbId'])['name']);bump(t);key='acceptOffer';data=t
  elif 'customerReply(' in q:
   seen.append('customerReply');t=get_ticket(v)
   t['messages'].append({'id':v['messageId'],'sender':'CUSTOMER','senderName':'Customer','body':v['body']})
   if t['status']=='PENDING':t['status']='OPEN'
   if t['channel']=='CHAT':t['chatActive']=True
   bump(t);key='customerReply';data=t
  elif 'reply(' in q:
   seen.append('reply');t=get_ticket(v)
   t['messages'].append({'id':v['messageId'],'sender':'BIRB','senderName':get_birb(t['birbId'])['name'],'body':v['body']});bump(t);key='reply';data=t
  elif 'changeTicketStatus(' in q:
   seen.append('changeTicketStatus');t=get_ticket(v);assert v['version']==t['version']
   t['status']=v['status'];bump(t);key='changeTicketStatus';data=t
  elif 'convertTicket(' in q:
   seen.append('convertTicket');t=get_ticket(v);assert policies['convertEnabled']
   convert(t);key='convertTicket';data=t
  elif 'endChat(' in q:
   seen.append('endChat');t=get_ticket(v);assert v['expectedPolicyVersion']==policies['version']
   if policies['convertEnabled'] and policies['endChatMode']=='CONVERT':convert(t)
   else:release(t);t.update(status='CLOSED',routingPhase='NONE',chatActive=False,offerId='');bump(t)
   key='endChat';data=t
  elif 'closeTicket(' in q:
   seen.append('closeTicket');t=get_ticket(v);release(t)
   t.update(status='CLOSED',routingPhase='NONE',chatActive=False,offerId='');bump(t);key='closeTicket';data=t
  else:
   route.fulfill(status=400,json={'errors':[{'message':'Unexpected fixture operation'}]});return
  route.fulfill(status=200,json={'data':{key:data}})
 page.route('**/api/v1/**',handle);page.route('**/graphql',handle)
 page.goto(url)
 expect(page.get_by_text('Office connected')).to_be_visible(timeout=20000)
 page.get_by_role('button',name='✦ Recruit birb').click()
 page.get_by_role('button',name='cockatiel Butter yellow').click()
 page.get_by_label('Name',exact=True).fill('Lulu')
 page.get_by_role('button',name='✦ Welcome aboard').click()
 expect(page.get_by_role('button',name='Online',exact=True)).to_be_visible(timeout=10000)
 page.get_by_role('button',name='Online',exact=True).click()
 expect(page.get_by_text('1 online',exact=True)).to_be_visible()
 # Virtual presence changes are backend-returned, independently of availability.
 page.get_by_role('button',name='Close laptop for Lulu').click()
 expect(page.get_by_text('Laptop closed · disconnected',exact=True)).to_be_visible()
 expect(page.get_by_role('button',name='Online',exact=True)).to_have_attribute('aria-pressed','true')
 page.get_by_role('button',name='Walk away for Lulu').click()
 expect(page.get_by_text('Away from desk · idle',exact=True)).to_be_visible()
 page.get_by_role('button',name='Open laptop for Lulu').click()
 expect(page.get_by_text('Laptop open',exact=True)).to_be_visible()
 page.get_by_role('button',name='Return to desk for Lulu').click()
 expect(page.get_by_text('At desk',exact=True)).to_be_visible()
 # Custom states use backend definitions; destination picker shows original art.
 page.get_by_role('button',name='Settings',exact=False).first.click()
 dialog=page.get_by_role('dialog',name='Office settings')
 expect(dialog.get_by_role('listitem')).to_have_count(3)
 dialog.get_by_role('button',name='+ Add custom state').click()
 dialog.get_by_label('State name').fill('Sleeping')
 expect(dialog.get_by_role('checkbox',name='Chat',exact=False)).not_to_be_checked()
 expect(dialog.get_by_role('checkbox',name='Email',exact=False)).to_be_checked()
 dialog.get_by_role('button',name='Choose destination: Sofa').click()
 page.get_by_role('dialog',name='Choose a destination').get_by_role('button',name='Sofa',exact=False).click()
 dialog.get_by_role('button',name='Save state').click()
 expect(dialog.get_by_text('Sleeping',exact=True)).to_be_visible()
 dialog.get_by_role('button',name='Edit Sleeping').click()
 dialog.get_by_label('State name').fill('Sleep Break')
 dialog.get_by_role('button',name='Save state').click()
 expect(dialog.get_by_text('Sleep Break',exact=True)).to_be_visible()
 dialog.get_by_role('button',name='Close',exact=True).click()
 page.get_by_role('button',name='Sleep Break',exact=True).click()
 expect(page.get_by_role('button',name='Sleep Break',exact=True)).to_have_attribute('aria-pressed','true')
 page.get_by_role('button',name='Settings',exact=False).first.click()
 dialog.get_by_role('button',name='Delete Sleep Break').click()
 expect(dialog.get_by_text('Birbs and timeout rules using this state fall back to Offline.')).to_be_visible()
 dialog.get_by_role('button',name='Delete state').click()
 expect(dialog.get_by_role('listitem')).to_have_count(3)
 dialog.get_by_role('button',name='Team & timeouts').click()
 dialog.get_by_label('Chat ticket limit',exact=False).fill('3')
 dialog.get_by_label('Idle timeout (seconds)',exact=False).fill('60')
 dialog.get_by_label('Disconnect timeout (seconds)',exact=False).fill('0')
 dialog.get_by_role('button',name='Save team settings').click()
 expect(dialog.get_by_label('Chat ticket limit',exact=False)).to_have_value('3')
 page.screenshot(path=str(out/'frontend-team-settings.png'),full_page=True)
 dialog.get_by_role('button',name='Close',exact=True).click()
 expect(page.get_by_role('button',name='Offline',exact=True)).to_have_attribute('aria-pressed','true')
 expect(page.get_by_text('0/3',exact=True)).to_be_visible()
 page.get_by_role('button',name='Online',exact=True).click()
 page.get_by_role('button',name='Manage Lulu').click()
 profile=page.get_by_role('dialog',name='Manage Lulu')
 profile.get_by_label('Name',exact=True).fill('Lulu CEO')
 profile.get_by_role('button',name='cockatiel Pearl grey').click()
 profile.get_by_role('button',name='Save profile').click()
 expect(page.get_by_role('button',name='Manage Lulu CEO')).to_be_visible()
 # Give the actual Phaser scene time to draw the original map and walk to the desk.
 page.wait_for_timeout(3000)
 expect(page.locator('canvas')).to_be_visible()
 # Verify the real scene switched from legacy fallback to the approved Coco atlas.
 label=page.locator('.map-birb-label[data-variant="coco"]')
 expect(label).to_have_attribute('data-motion','work',timeout=10000)
 def tap_birb_canvas():
  canvas=page.locator('canvas');box=canvas.bounding_box()
  canvas.click(position={'x':box['width']*13.5/40,'y':box['height']*7.5/30})
  inbox=page.get_by_role('dialog',name='Lulu CEO’s inbox')
  expect(inbox).to_be_visible()
  inbox.get_by_role('button',name='Close',exact=True).click()
 tap_birb_canvas()
 page.get_by_text('Play with the office',exact=True).click()
 page.get_by_label('Choose birb motion').select_option('scritch')
 page.get_by_role('button',name='Play motion',exact=True).click()
 expect(label).to_have_attribute('data-pose','49',timeout=7000)
 tap_birb_canvas()
 page.get_by_label('Choose birb motion').select_option('wiggleSide')
 page.get_by_role('button',name='Play motion',exact=True).click()
 expect(label).to_have_attribute('data-motion','wiggleSide')
 expect(label).to_have_attribute('data-motion','work',timeout=6000)
 page.get_by_text('Play with the office',exact=True).click()
 page.screenshot(path=str(out/'frontend-desktop.png'),full_page=True)
 page.get_by_role('button',name='Ask a birb',exact=False).click()
 page.get_by_label('Name',exact=True).fill('Customer')
 page.get_by_label('Subject').fill('Seed questions')
 page.get_by_label('Message',exact=True).fill('Hi birb!')
 page.get_by_role('button',name='Start chat').click()
 expect(page.get_by_text('A birb is checking your ticket…')).to_be_visible()
 page.get_by_role('button',name='Close chat window').click()
 expect(page.locator('.map-ticket-alert')).to_be_visible()
 page.get_by_role('button',name='Inbox',exact=False).first.click()
 page.get_by_role('button',name='✓ Accept ticket').click()
 expect(page.get_by_label('Reply as Lulu CEO')).to_be_visible()
 page.get_by_label('Reply as Lulu CEO').fill('Hello! I can help.')
 page.get_by_role('button',name='Send reply').click()
 expect(page.get_by_text('Hello! I can help.',exact=True).first).to_be_visible()
 page.get_by_role('button',name='Pending',exact=True).click()
 expect(page.get_by_role('button',name='Pending',exact=True)).to_have_attribute('aria-pressed','true')
 page.screenshot(path=str(out/'frontend-inbox.png'),full_page=True)
 page.get_by_role('button',name='Close',exact=True).click()
 # The customer can reply, resume a ticket, and explicitly end the live chat.
 page.get_by_role('button',name='Ask a birb',exact=False).click()
 customer=page.get_by_role('region',name='Ask a Birb')
 customer.get_by_label('Your reply').fill('One more seed, please.')
 customer.get_by_role('button',name='Send follow-up').click()
 expect(customer.get_by_text('One more seed, please.',exact=True)).to_be_visible()
 expect(customer.get_by_text('Open',exact=True)).to_be_visible()
 customer.get_by_role('button',name='End chat',exact=True).click()
 customer.get_by_role('button',name='Confirm end chat').click()
 expect(customer.get_by_text('Thanks for visiting! Your ticket has been closed.')).to_be_visible()
 customer.get_by_role('button',name='Close chat window').click()
 # Enable conversion and choose the end-chat policy from actual team settings.
 page.get_by_role('button',name='Settings',exact=False).first.click()
 dialog.get_by_role('button',name='Team & timeouts').click()
 dialog.get_by_role('checkbox',name='Allow chat-to-email conversion').check()
 dialog.get_by_label('When a customer ends chat').select_option('CONVERT')
 dialog.get_by_role('button',name='Save team settings').click()
 expect(dialog.get_by_label('When a customer ends chat')).to_have_value('CONVERT')
 dialog.get_by_role('button',name='Close',exact=True).click()
 page.get_by_role('button',name='Ask a birb',exact=False).click()
 customer.get_by_role('button',name='Start a new request').click()
 customer.get_by_label('Subject').fill('Convert on end')
 customer.get_by_label('Message',exact=True).fill('A demo question.')
 customer.get_by_role('button',name='Start chat').click()
 expect(customer.get_by_role('button',name='End chat',exact=True)).to_be_visible()
 customer.get_by_role('button',name='End chat',exact=True).click()
 expect(customer.get_by_text('End the live chat and continue this ticket as email?')).to_be_visible()
 customer.get_by_role('button',name='Confirm end chat').click()
 expect(customer.get_by_text('✉ Email',exact=True)).to_be_visible()
 # New chat + explicit manual conversion in the office inbox.
 customer.get_by_role('button',name='Start a new request').click()
 customer.get_by_label('Subject').fill('Manual conversion')
 customer.get_by_label('Message',exact=True).fill('Question about seeds.')
 customer.get_by_role('button',name='Start chat').click()
 expect(customer.get_by_role('button',name='End chat',exact=True)).to_be_visible()
 customer.get_by_role('button',name='Close chat window').click()
 page.get_by_role('button',name='Inbox',exact=False).first.click()
 page.get_by_role('button',name='Manual conversion',exact=False).click()
 page.get_by_role('button',name='✉ Convert to email').click()
 page.get_by_role('button',name='Confirm conversion').click()
 expect(page.get_by_role('button',name='✉️ Manual conversion',exact=False)).to_be_visible()
 page.get_by_role('button',name='✓ Close ticket').click()
 page.get_by_role('button',name='Confirm close').click()
 expect(page.get_by_text('✓ This ticket is closed.')).to_be_visible()
 page.get_by_role('button',name='Close',exact=True).click()
 # Recruit/profile removal interaction works on a phone-sized viewport too.
 page.get_by_role('button',name='Switch to dark mode').click()
 page.set_viewport_size({'width':390,'height':844})
 page.wait_for_timeout(1200)
 assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth')
 page.screenshot(path=str(out/'frontend-mobile-dark.png'),full_page=True)
 page.get_by_role('button',name='Ask a birb',exact=False).click()
 customer.get_by_role('button',name='Start a new request').click()
 customer.get_by_label('Subject').fill('Still waiting')
 customer.get_by_label('Message',exact=True).fill('A ticket for transfer.')
 customer.get_by_role('button',name='Start chat').click()
 expect(customer.get_by_text('A birb is checking your ticket…')).to_be_visible()
 customer.get_by_role('button',name='Close chat window').click()
 page.get_by_role('button',name='Manage Lulu CEO').click()
 profile=page.get_by_role('dialog',name='Manage Lulu CEO')
 profile.get_by_role('button',name='Remove birb').click()
 expect(profile.get_by_text('This cannot be undone.')).to_be_visible()
 profile.get_by_role('button',name='Yes, remove Lulu CEO').click()
 expect(page.get_by_text('A very quiet office.')).to_be_visible()
 page.get_by_role('button',name='Inbox',exact=False).first.click()
 page.get_by_role('button',name='Still waiting',exact=False).click()
 expect(page.get_by_text('A ticket for transfer.',exact=True)).to_be_visible()
 expect(page.get_by_text('Waiting for birb',exact=False).first).to_be_visible()
 assert not errors,errors
 print('Passed: offline blocked state; desktop/mobile; original room canvas; recruit/state; settings, profile edit/remove, presence, customer followup, policy/manual conversion, status/close via GraphQL fixture; no page errors.',seen)
 browser.close()
srv.shutdown()
