import {test,expect} from '@playwright/test';
import path from 'node:path';

// Exercise the shared visible listbox; read the bridge only to identify an option label.
async function chooseSelect(page, label, value, scope = page) {
  const trigger = scope.getByRole('button', { name: new RegExp(label) })
  const bridge = trigger.locator('xpath=ancestor::*[@data-ui-control="select"][1]').locator('select')
  const readLabel = () => bridge.locator('option').evaluateAll((options, target) => options.find(option => option.value === target)?.textContent, value)
  await expect.poll(readLabel).toBeTruthy()
  const optionLabel = await readLabel()
  await trigger.click()
  await page.getByRole('option', { name: optionLabel, exact: true }).click()
}

const today = new Intl.DateTimeFormat('sv-SE', {timeZone:'Asia/Ho_Chi_Minh'}).format(new Date());
const future = n => new Intl.DateTimeFormat('sv-SE', {timeZone:'Asia/Ho_Chi_Minh'}).format(new Date(Date.now()+n*86400000));
async function setup(page) {
 await page.addInitScript(()=>{localStorage.setItem('bms_access_token','overlay-fixture');localStorage.setItem('bms_user_info',JSON.stringify({user_id:1,role_code:'owner',full_name:'UI Test'}));sessionStorage.setItem('bms_selected_location','1')});
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{
 const p=new URL(route.request().url()).pathname;let data=[];
 if(p.includes('/realtime/'))return route.fulfill({contentType:'text/event-stream',body:'\n'});
 if(p==='/api/owner/locations')data=[{id:1,name:'Sân UI',status:'ACTIVE'}];
 else if(p==='/api/owner/vouchers')data={content:[],totalPages:0};
 else if(p.includes('notifications'))data=p.endsWith('unread-count')?{unread:0}:{content:[],totalPages:0};
 return route.fulfill({json:{success:true,data}})});
 await page.goto('/owner/workspace?tab=rewards');
}

const snapshot = page => page.evaluate(() => ({
 y:scrollY, width:document.documentElement.clientWidth,
 side:[...document.querySelectorAll('aside[aria-label]')].filter(e=>e.getAttribute('aria-label').startsWith('Điều hướng')).map(e=>({y:e.getBoundingClientRect().y,x:e.getBoundingClientRect().x,scroll:e.scrollTop})),
 html:document.documentElement.style.cssText, body:document.body.style.cssText,
}));
async function longPage(page) {
 await page.evaluate(()=>document.fonts.ready);
 await page.evaluate(()=>{document.querySelector('main').style.minHeight='2500px';const side=document.querySelector('aside[aria-label^="Điều hướng"]');if(side){side.style.maxHeight='260px';side.scrollTop=80;}window.scrollTo(0,450)});
}
for (const width of [1366,1024,768,360,320]) test('welcome layout and sidebar '+width, async ({page},testInfo)=>{
 await page.setViewportSize({width,height:800});await setup(page);
 const launch=page.getByRole('button',{name:'Tạo ưu đãi người mới',exact:true});await expect(launch).toBeVisible();await longPage(page);
 await launch.focus();const before=await snapshot(page);await launch.click();
 const dialog=page.getByRole('dialog',{name:'Tạo ưu đãi người mới',exact:true});await dialog.locator('[data-modal-body]').evaluate(e=>e.scrollTop=40);const locked=await snapshot(page);expect(locked.side).toEqual(before.side);expect(locked.width).toBe(before.width);
 const trigger=dialog.getByRole('button',{name:/Kiểu giảm/});await trigger.click();await expect(page.getByRole('listbox')).toBeVisible();
 expect(await snapshot(page)).toEqual(locked);
 const option=page.getByRole('option',{name:/Phần trăm/});const box=await option.boundingBox();expect(box.x).toBeGreaterThanOrEqual(0);expect(box.x+box.width).toBeLessThanOrEqual(width+1);expect(box.y).toBeGreaterThanOrEqual(0);expect(box.y+box.height).toBeLessThanOrEqual(801);
 await page.keyboard.press('Escape');await expect(dialog).toBeVisible();await expect(trigger).toBeFocused();expect(await snapshot(page)).toEqual(locked);
 await chooseSelect(page,'Kiểu giảm','PERCENT',dialog);expect((await snapshot(page)).side).toEqual(locked.side);
 await dialog.locator('[data-modal-body]').evaluate(e=>e.scrollTop=0);await page.screenshot({path:path.join(process.env.UI_ARTIFACT_DIR||testInfo.outputDir,'welcome-top-'+width+'.png')});
 const group=dialog.getByRole('group',{name:'Thời hạn và điều kiện'});const panel=group.getByLabel('Chính sách ưu đãi người mới');await expect(panel.locator('li')).toHaveCount(3);
 const sizes=await panel.evaluate(e=>({w:e.getBoundingClientRect().width,parent:e.parentElement.clientWidth,top:e.getBoundingClientRect().top,bottom:e.getBoundingClientRect().bottom}));expect(sizes.w).toBeGreaterThan(sizes.parent*.85);
 await dialog.getByLabel('Đơn tối thiểu (đồng)',{exact:true}).scrollIntoViewIfNeeded();const input=await dialog.getByLabel('Đơn tối thiểu (đồng)',{exact:true}).boundingBox();const panelAfter=await panel.boundingBox();expect(input.y).toBeGreaterThan(panelAfter.y+panelAfter.height);
 for(const name of ['Hủy','Tạo và phát hành']){const b=await dialog.getByRole('button',{name,exact:true}).boundingBox();expect(b.y).toBeGreaterThanOrEqual(0);expect(b.y+b.height).toBeLessThanOrEqual(800);}
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
 const limits=dialog.getByLabel('Giới hạn ưu đãi người mới');await limits.scrollIntoViewIfNeeded();
 expect(await limits.evaluate(e=>e.getBoundingClientRect().width/e.parentElement.clientWidth)).toBeGreaterThan(.85);
 await page.screenshot({path:path.join(process.env.UI_ARTIFACT_DIR||testInfo.outputDir,'welcome-limits-'+width+'.png')});
 await page.screenshot({path:testInfo.outputPath('welcome.png')});await dialog.getByRole('button',{name:'Hủy',exact:true}).click();await expect(launch).toBeFocused();
 const after=await snapshot(page);expect(after.side).toEqual(before.side);expect(after.y).toBe(before.y);expect(after.html).toBe(before.html);expect(after.body).toBe(before.body);
});
async function rolePage(page,role){
 await page.addInitScript(role=>{localStorage.setItem('bms_access_token','overlay-fixture');localStorage.setItem('bms_user_info',JSON.stringify({user_id:7,role_code:role,full_name:'UI Test',facility_id:1}));sessionStorage.setItem('bms_selected_location','1')},role);
 await page.route(url=>url.pathname.startsWith('/api/'),route=>{const p=new URL(route.request().url()).pathname;let data=[];
 if(p.includes('/realtime/'))return route.fulfill({contentType:'text/event-stream',body:'\n'});
 if(p==='/api/staff/dashboards/me')data={locationId:1,locationName:'Sân UI',todayBookings:[],pendingPayments:[],courts:[]};
 else if(p==='/api/locations/1/schedules')data={date:today,maxDate:future(30),courts:[{courtId:1,name:'Sân A',slots:[{time:'10:00',status:'AVAILABLE',price:50000}]}]};
 else if(p==='/api/locations/1')data={id:1,name:'Sân UI',status:'ACTIVE'};
 else if(p.includes('notifications'))data=p.endsWith('unread-count')?{unread:0}:{content:[],totalPages:0};
 return route.fulfill({json:{success:true,data}})});
 await page.goto(role==='admin'?'/admin/facilities':'/staff/dashboard');await expect(page.locator('main')).toBeVisible();
}
async function mountControls(page){
 await page.evaluate(async()=>{
 const {default:React}=await import('/node_modules/.vite/deps/react.js'),{default:{createRoot}}=await import('/node_modules/.vite/deps/react-dom_client.js');
 const {Modal}=await import('/src/components/common/Modal.jsx');const {Select,DatePicker,ActionMenu,FormField,Input}=await import('/src/components/ui/index.js');const h=React.createElement;
 const host=document.createElement('div');host.id='overlay-fixture';document.querySelector('main').append(host);
 function Fixture(){const [open,setOpen]=React.useState(false);return h(React.Fragment,null,h('button',{onClick:()=>setOpen(true)},'Overlay fixture'),open&&h(Modal,{title:'Overlay regression',onClose:()=>setOpen(false)},
 h(FormField,{label:'Short label',hint:'Short helper'},h(Input,{})),
 h(FormField,{label:'Long label that occupies more than one line',hint:'Long guidance remains visible with validation errors.',hintLayout:'panel',error:'Fixture error'},h(Input,{})),
 h(Select,{'aria-label':'Fixture select',options:[['a','Alpha'],['b','Beta']]}),
 h(Select,{'aria-label':'Fixture combo',searchable:true,options:[['a','Alpha'],['b','Beta']]}),
 h(DatePicker,{'aria-label':'Fixture date',defaultValue:'2026-12-04'}),h(ActionMenu,{label:'Fixture menu',items:[{id:'one',label:'Menu action',onAction:()=>{}}]}),
 h('button',{onClick:()=>setOpen(false)},'Close fixture')))}
 createRoot(host,{identifierPrefix:'overlay-fixture-'}).render(h(Fixture));
 });
}
for(const role of ['staff','admin'])for(const width of [1366,360])test(role+' shared overlays '+width,async({page})=>{
 const errors=[];page.on('pageerror',e=>errors.push(e.message));await page.setViewportSize({width,height:800});await rolePage(page,role);await mountControls(page);await longPage(page);
 const launch=page.getByRole('button',{name:'Overlay fixture',exact:true});await launch.click();const dialog=page.getByRole('dialog',{name:'Overlay regression',exact:true});await expect(dialog).toBeVisible();await page.evaluate(()=>document.fonts.ready);const initial=await snapshot(page);
 for(const name of ['Fixture select','Fixture date','Fixture menu']){
  const trigger=dialog.getByRole('button',{name:new RegExp(name)});await trigger.click();
  const popup=page.locator('[data-rac][data-placement]').last();await expect(popup).toBeVisible();expect(await popup.evaluate(e=>{const r=e.getBoundingClientRect();return e.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))})).toBe(true);const box=await popup.boundingBox();expect(box.x).toBeGreaterThanOrEqual(-1);expect(box.x+box.width).toBeLessThanOrEqual(width+1);expect(box.y).toBeGreaterThanOrEqual(-1);expect(box.y+box.height).toBeLessThanOrEqual(801);
  expect(await snapshot(page)).toEqual(initial);await page.keyboard.press('Escape');await expect(dialog).toBeVisible();await expect(trigger).toBeFocused();expect(await snapshot(page)).toEqual(initial);
 }
 const combo=dialog.getByRole('combobox',{name:'Fixture combo'});await combo.fill('Bet');await page.getByRole('option',{name:'Beta',exact:true}).click();expect(await snapshot(page)).toEqual(initial);await expect(combo).toHaveValue('Beta');
 await expect(dialog.getByText('Long guidance remains visible with validation errors.')).toBeVisible();await expect(dialog.getByText('Fixture error',{exact:true})).toBeVisible();
 await dialog.getByRole('button',{name:'Close fixture',exact:true}).click();await expect(launch).toBeFocused();expect(errors).toEqual([]);
});

for(const width of [1366,360])test('staff walk-in calendar '+width,async({page})=>{
 await page.setViewportSize({width,height:800});await rolePage(page,'staff');await longPage(page);
 const launch=page.getByRole('button',{name:'+ Đặt tại quầy',exact:true});await launch.click();const dialog=page.getByRole('dialog',{name:'Đặt sân tại quầy',exact:true});await expect(dialog.getByLabel('Tên khách hàng',{exact:true})).toBeFocused();
 const trigger=dialog.getByRole('button',{name:'Ngày chơi',exact:true});await trigger.click();await expect(dialog.getByRole('grid',{name:/Lịch chọn ngày/})).toBeVisible();const open=await snapshot(page);await page.keyboard.press('Escape');await expect(dialog).toBeVisible();await expect(trigger).toBeFocused();expect((await snapshot(page)).side).toEqual(open.side);
 await dialog.getByRole('button',{name:'Đóng',exact:true}).click();await expect(launch).toBeFocused();
});
