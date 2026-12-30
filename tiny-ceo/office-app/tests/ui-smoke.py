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
 policies={'chatLimit':5,'emailLimit':5,'idleSeconds':600,'disconnectSeconds':30,'idleStateId':'core-away','disconnectStateId':'core-offline','version':'1'}
 settings={'states':states,'policies':policies}
 page=browser.new_page(viewport={'width':1440,'height':1000},service_workers='block')
 errors=[]
 page.on('pageerror',lambda e:errors.append(str(e)))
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
   b={'id':v['birbId'],'name':v['name'],'species':v['species'],'colour':v['colour'],'state':'OFFLINE','connected':True,'atDesk':True,'idleDueAt':'','disconnectDueAt':'','room':'Headquarters','x':13,'y':7,'version':'1','chatUsed':0,'emailUsed':0,'chatMax':5,'emailMax':5}
   birbs.append(b);key='recruitBirb';data=b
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
  elif 'updatePolicies(' in q:
   seen.append('updatePolicies');assert v['version']==policies['version']
   policies.update(v);policies['version']=str(int(policies['version'])+1)
   for birb in birbs:birb.update(chatMax=policies['chatLimit'],emailMax=policies['emailLimit'])
   key='updatePolicies';data=policies
  elif 'createTicket(' in q:
   seen.append('createTicket');assert v['customerEmail'].endswith('.test')
   b=birbs[0];b['chatUsed']=1
   t={'id':v['ticketId'],'channel':v['channel'],'chatActive':v['channel']=='CHAT','retryPaused':False,'status':'NEW','routingPhase':'OFFERED','subject':v['subject'],'birbId':'','offerId':str(uuid.uuid4()),'offeredBirbId':b['id'],'version':'2','messages':[{'id':v['firstMessageId'],'sender':'CUSTOMER','body':v['message']}]}
   tickets.append(t);key='createTicket';data=t
  elif 'acceptOffer(' in q:
   seen.append('acceptOffer');t=tickets[0];assert v['offerId']==t['offerId']
   t.update(status='OPEN',routingPhase='ASSIGNED',birbId=t['offeredBirbId'],version='3');key='acceptOffer';data=t
  elif 'reply(' in q:
   seen.append('reply');t=tickets[0];t['messages'].append({'id':v['messageId'],'sender':'BIRB','body':v['body']});key='reply';data=t
  elif 'closeTicket(' in q:
   seen.append('closeTicket');t=tickets[0];t.update(status='CLOSED',routingPhase='NONE',version='4');birbs[0]['chatUsed']=0;key='closeTicket';data=t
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
 # Give the actual Phaser scene time to draw the original map and walk to the desk.
 page.wait_for_timeout(3000)
 expect(page.locator('canvas')).to_be_visible()
 page.screenshot(path=str(out/'frontend-desktop.png'),full_page=True)
 page.get_by_role('button',name='Ask a birb',exact=False).click()
 page.get_by_label('Name',exact=True).fill('Customer')
 page.get_by_label('Subject').fill('Seed questions')
 page.get_by_label('Message',exact=True).fill('Hi birb!')
 page.get_by_role('button',name='Start chat').click()
 expect(page.get_by_text('A birb is checking your ticket…')).to_be_visible()
 page.get_by_role('button',name='Close chat window').click()
 page.get_by_role('button',name='Inbox',exact=False).first.click()
 page.get_by_role('button',name='✓ Accept ticket').click()
 expect(page.get_by_label('Reply as Lulu')).to_be_visible()
 page.get_by_label('Reply as Lulu').fill('Hello! I can help.')
 page.get_by_role('button',name='Send reply').click()
 expect(page.get_by_text('Hello! I can help.',exact=True).first).to_be_visible()
 page.screenshot(path=str(out/'frontend-inbox.png'),full_page=True)
 page.get_by_role('button',name='✓ Close ticket').click()
 expect(page.get_by_text('✓ This ticket is closed.')).to_be_visible()
 page.get_by_role('button',name='Close',exact=True).click()
 page.get_by_role('button',name='Switch to dark mode').click()
 page.set_viewport_size({'width':390,'height':844})
 page.wait_for_timeout(1200)
 assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth')
 page.screenshot(path=str(out/'frontend-mobile-dark.png'),full_page=True)
 assert not errors,errors
 print('Passed: offline blocked state; desktop/mobile; original room canvas; recruit/state; settings CRUD/policies, virtual presence and create/accept/reply/close via GraphQL fixture; no page errors.',seen)
 browser.close()
srv.shutdown()
