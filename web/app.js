'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const connectKey='tag-it-device-key';
  const fragment=new URLSearchParams(location.hash.slice(1));
  const incoming=fragment.get('key');
  const query=new URLSearchParams(location.search);
  if(location.hash || location.search) history.replaceState(null,'','/');
  let key='';
  let storageWarning='';
  try {
    key = (incoming || localStorage.getItem(connectKey) || '').trim();
    if(incoming && key) localStorage.setItem(connectKey,key);
  } catch {
    storageWarning='浏览器拒绝保存连接信息。下次访问时需要重新配对。';
  }
  const savedHint='图和笔记先存到这台设备，点上传才会发送。';
  const offlineHint='电脑暂时不可达。图和笔记保留在草稿里，恢复后请手动上传。';
  const localError='本机存储失败。请保留原图，检查浏览器的存储权限与可用空间。';
  const idPattern=/^[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/i;
  let page='capture', generation=0, row, picture=null, dirty=false, changing=false;
  let lastWrite=Promise.resolve(true), imageDirty=false, revision=0;
  let network=null, installed=false, authInvalid=false, installer=null;
  let pendingDelete, resultBack='capture';
  const urls=[], remoteURLs=[];
  const show=(id,yes)=>{$(id).hidden=!yes;};
  const text=(id,msg)=>{$(id).textContent=msg;};
  const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
  const httpError=(status,msg)=>Object.assign(new Error(msg),{status});
  // An interrupted response doesn't tell us whether the POST was committed.
  const uncertain=e=>!e.status||e.status>=500||[408,425,429].includes(e.status);
  const receipt=(r,id)=>r?.id===id&&['queued','running','done','error'].includes(r.status);
  function url(blob,bucket=urls) {
    const v=URL.createObjectURL(blob);
    bucket.push(v);
    return v;
  }
  function revoke(bucket) {
    for(const v of bucket.splice(0)) URL.revokeObjectURL(v);
  }
  function message(s='',warning=false) {
    text('message',s);
    show('message',!!s);
    $('message').classList.toggle('warn',warning);
  }
  function alertUser(s){message(s,true);window.scrollTo(0,0);}
  function safe(fn){
    return async e=>{
      try { await fn(e); }
      catch(err) { alertUser(err instanceof DOMException?localError:err.message||'操作失败，请重试。'); }
    };
  }
  function health() {
    text('connection',!key?'连接电脑':authInvalid?'重新配对':network===false?'电脑离线':network?'已连接':'已配对');
    $('health').className=network===false?'offline':key&&!authInvalid&&network?'online':'';
    text('offline-hint',network===false?offlineHint:
      authInvalid?'连接密钥未通过验证，点右上角重新配对。':
      !key?'还没配对？可以先存草稿，之后点右上角「连接电脑」。':
      !installed?'离线页面尚未就绪，请保持联网并使用 HTTPS 或本机地址。':'');
  }
  async function request(path,options={}) {
    const {body,timeout=12000,publicRequest=false,asImage=false}=options;
    if(!publicRequest && !key) throw new Error('请先连接电脑。');
    const controller=new AbortController();
    const timer=setTimeout(()=>controller.abort(),timeout);
    let response;
    try {
      response=await fetch('/api/'+path,{
        method:body?'POST':'GET',body,cache:'no-store',mode:'same-origin',redirect:'error',
        signal:controller.signal,headers:publicRequest?{}:{Authorization:'Bearer '+key}
      });
      if(response.status===401||response.status===403){
        authInvalid=true; network=true;
        throw httpError(response.status,'连接密钥未通过验证，请点右上角重新配对。');
      }
      if(response.status>=500) {
        network=false;
        throw httpError(response.status,'电脑服务暂时不可用（HTTP '+response.status+'）。');
      }
      if(response.status===413 && !response.headers.get('content-type')?.includes('application/json'))
        throw httpError(413,'文件过大，请使用 16 MB 以内的图片。');
      if(response.ok && asImage) {
        if(!response.headers.get('content-type')?.startsWith('image/')) throw new Error('无法读取图片。');
        return await response.blob();
      }
      let out;
      try { out=await response.json(); }
      catch {
        network=false;
        throw httpError(response.ok?0:response.status,'没有收到 Tag-it 的有效响应，请检查连接。');
      }
      network=true;
      if(!response.ok) throw httpError(response.status,String(out?.error || '请求失败，请稍后重试。').slice(0,300));
      if(!publicRequest) authInvalid=false;
      return out;
    } catch(e) {
      if(e instanceof TypeError || e.name==='AbortError'){
        network=false;
        throw new Error('无法连接电脑，请确认网络和服务状态。');
      }
      throw e;
    } finally { clearTimeout(timer);health(); }
  }
  // Read-only recovery for a lost receipt or a temporary failure during polling.
  // A retry here must never send the picture, or use somebody else's latest result.
  async function lookup(id,seq,onRetry){
    let last;
    for(const ms of [0,900,2200]){
      if(ms)await sleep(ms);
      if(seq!==generation)return null;
      try{
        const record=await request('items/'+id,{timeout:6500});
        if(!receipt(record,id))throw new Error('记录编号或状态不匹配。');
        return record;
      }catch(e){
        if(seq!==generation)return null;
        if(e.status!==404&&!uncertain(e))throw e;
        last=e;
        if(!navigator.onLine)throw e;
        onRetry();
      }
    }
    if(seq!==generation)return null;
    const recent=await request('items?limit=30',{timeout:6500});
    const found=recent?.items?.find(r=>receipt(r,id));
    if(found)return found;
    throw last;
  }
  async function check(){
    if(!navigator.onLine) network=false;
    else try {const h=await request('health',{publicRequest:true,timeout:4500});network=h?.ok===true;}
    catch{network=false;}
    health();
  }
  function settings(){
    $('key').value='';
    $('key').placeholder=key?'粘贴新的连接密钥':'粘贴连接密钥';
    text('pair-help',key?'当前浏览器已保存一份连接密钥。':'可先关闭此窗口，继续离线收图。');
    show('manage',!!key);
    $('settings').showModal();
  }
  $('pair').onclick=settings;
  document.querySelectorAll('[data-close]').forEach(btn=>btn.onclick=()=>btn.closest('dialog').close());
  $('copy').onclick=async()=>{
    try {await navigator.clipboard.writeText(key);text('pair-help','已复制。请只发给自己的设备，使用后清空剪贴板。');}
    catch {text('pair-help','剪贴板不可用，请在电脑上的配对文件中查看。');}
  };
  $('forget').onclick=()=>{
    try {localStorage.removeItem(connectKey);}
    catch {text('pair-help','无法清除连接信息，请检查浏览器权限。');return;}
    key='';authInvalid=false;
    $('settings').close();
    draw('capture');
    health();
    message('已解除配对。保存在本机的草稿仍可查看。');
  };
  $('form').onsubmit=safe(async e=>{
    e.preventDefault();
    const input=$('key').value.trim();
    if(!input || !/^[\x21-\x7E]+$/.test(input)){
      text('pair-help','请粘贴电脑端提供的连接密钥。');return;
    }
    try {localStorage.setItem(connectKey,input);}
    catch {text('pair-help','请允许此站点使用本地存储。');return;}
    key=input;authInvalid=false;$('key').value='';$('settings').close();health();
    if(page==='remote') await listing('remote');
    else message('连接密钥已保存。点上传时会验证连接。');
    check();
  });
  function busy(value){
    changing=value;
    for(const id of ['drop','change','upload','keep','blank','note','pair']) $(id).disabled=value;
    document.querySelectorAll('header button').forEach(btn=>btn.disabled=value);
  }
  function draw(next){
    generation++;
    revoke(remoteURLs);
    $('result-image').removeAttribute('src');
    page=next;
    const tab=next==='result'?resultBack:page;
    document.querySelectorAll('nav button').forEach(b=>{
      if(b.dataset.page===tab)b.setAttribute('aria-current','page');
      else b.removeAttribute('aria-current');
    });
    show('capture',page==='capture');
    show('list',page==='local'||page==='remote');
    show('result',page==='result');
    $('grid').replaceChildren();
    message();
    window.scrollTo(0,0);
    return generation;
  }
  async function count(){
    try {text('count',(await Drafts.all()).length);}
    catch {text('count','—');}
  }
  // Only remove an unchanged local draft after the same UUID has completed.
  async function reconcile(records,seq){
    const completed=new Set(records.filter(r=>r.status==='done'&&idPattern.test(r.id)).map(r=>r.id));
    if(!completed.size)return;
    try {
      const matches=(await Drafts.all()).filter(r=>completed.has(r.remote));
      if(seq!==generation)return;
      // Detach the completed editor before queuing a delete. Switching back to
      // capture while IndexedDB is busy must not edit a soon-to-be-deleted row.
      if(completed.has(row.remote)&&!dirty)clear();
      for(const m of matches){
        if(seq!==generation)return;
        if(m.id===row.id&&(dirty||m.remote!==row.remote))continue;
        await Drafts.remove(m.id,m.remote);
      }
      if(matches.length)count();
    }catch{
      if(seq===generation)message('标签已生成，未能清除本机草稿。',true);
    }
  }
  function editor(){
    revoke(urls);
    show('preview',!!picture);show('drop',!picture);
    if(picture)$('photo').src=url(picture);else $('photo').removeAttribute('src');
    $('note').value=row.note;
    text('length',row.note.length+' / 2000');
    text('saved',picture||row.note?'已保存在本机草稿。':savedHint);
    text('upload-label',row.remote?'重试上传':'上传并打标');
    show('blank',!!(picture||row.note));
    if(row.problem)message(row.problem,true);
  }
  function clear(){
    revision++;row=Drafts.create();picture=null;dirty=false;imageDirty=false;
    editor();
  }
  function save(){
    if(!dirty)return lastWrite;
    const snapshot={...row}, blob=imageDirty?picture:null;
    const version=revision;
    text('saved','正在保存到本机…');
    lastWrite=lastWrite.then(async()=>{
      try {
        if(snapshot.note||snapshot.name)await Drafts.save(snapshot,blob);
        else await Drafts.remove(snapshot.id);
        if(version===revision){
          dirty=imageDirty=false;
          text('saved',snapshot.note||snapshot.name?'已保存在本机草稿。':savedHint);
        }
        count();
        return true;
      } catch {
        if(version===revision){dirty=true;text('saved',localError);}
        return false;
      }
    });
    return lastWrite;
  }
  function changed(){
    revision++;
    row.updated=Date.now();
    // A second tab may already have reconciled the original draft.
    if(row.remote&&picture)imageDirty=true;
    row.remote=null;
    row.problem='';
    dirty=true;
    text('upload-label','上传并打标');
    show('blank',!!(picture||row.note));
    message();
    return save();
  }
  async function persisted(){
    if(!await save()){alertUser(localError);return false;}
    return true;
  }
  $('note').oninput=()=>{
    row.note=$('note').value;
    text('length',row.note.length+' / 2000');
    changed();
  };
  async function choose(file){
    if(changing||!file||page!=='capture')return;
    busy(true);
    try {
      picture=await Drafts.prepare(file);
      imageDirty=true;
      row.name=file.name||'粘贴的图片';
      editor();
      if(!await changed())alertUser(localError);
    } finally {busy(false);}
  }
  $('drop').onclick=$('change').onclick=()=>{$('file').value='';$('file').click();};
  $('file').onchange=safe(e=>choose(e.target.files[0]));
  document.addEventListener('paste',safe(async e=>{
    if(page!=='capture'||document.querySelector('dialog[open]')||changing)return;
    const images=[...(e.clipboardData?.files||[])].filter(f=>f.type.startsWith('image/'));
    if(!images.length)return;
    e.preventDefault();
    if(images.length!==1)return alertUser('一次只能选择一张图片。');
    await choose(images[0]);
  }));
  for(const type of ['dragover','drop'])document.addEventListener(type,e=>{
    if([...e.dataTransfer.types].includes('Files'))e.preventDefault();
  });
  const zone=document.querySelector('.photo');
  zone.ondragover=e=>{e.preventDefault();$('drop').classList.add('dragging');};
  zone.ondragleave=()=>$('drop').classList.remove('dragging');
  zone.ondrop=safe(e=>{
    e.preventDefault();$('drop').classList.remove('dragging');
    if(e.dataTransfer.files.length!==1)return alertUser('请一次拖入一张图片。');
    return choose(e.dataTransfer.files[0]);
  });
  $('photo').onerror=()=>alertUser('当前浏览器无法预览这张图，请确认文件有效。');
  function zoom(img){
    if(!img.getAttribute('src'))return;
    $('large').src=img.src;
    $('lightbox').showModal();
  }
  $('enlarge').onclick=()=>zoom($('photo'));
  $('open-view').onclick=()=>zoom($('result-image'));
  $('lightbox').onclose=()=>$('large').removeAttribute('src');
  $('blank').onclick=safe(async()=>{if(await persisted()) {message();clear();}});
  $('keep').onclick=safe(async()=>{
    if(!picture&&!row.note.trim())return alertUser('先选择图片或写一点喜欢的地方。');
    if(!await persisted())return;
    clear();
    await listing('local');
    message('已存到当前浏览器。打开一份草稿可继续写或手动上传。');
  });
  async function edit(id){
    if(!await persisted())return;
    const local=await Drafts.get(id);
    if(!local.row)return alertUser('没有找到这份草稿。请刷新列表。');
    revision++;row=local.row;picture=local.blob;dirty=imageDirty=false;
    draw('capture');editor();
  }
  function add(parent,kind,content='',cls=''){
    const el=document.createElement(kind);
    if(cls)el.className=cls;
    el.textContent=content;
    parent.append(el);
    return el;
  }
  function empty(why,action,fn){
    show('empty',true);
    text('empty-text',why);text('empty-action',action);
    $('empty-action').onclick=safe(fn);
  }
  function dateLabel(value){
    const d=new Date(value);
    if(Number.isNaN(d.valueOf()))return '';
    return d.toLocaleString('zh-CN',{month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'});
  }
  function card(r,local,seq){
    const tile=add($('grid'),'article','','tile');
    const open=add(tile,'button');
    open.onclick=safe(()=>local?edit(r.id):result(r,null,'remote'));
    const pic=add(open,'div',local&&!r.name?'仅笔记':'','pic');
    add(open,'strong',r.note||r.name||r.tags?.['内容']?.join(' · ')||'未写笔记');
    const bottom=add(tile,'div');
    add(bottom,'span',dateLabel(local?r.updated:r.created_at));
    if(local){
      if(r.remote)add(bottom,'span','待确认','state');
      const remove=add(bottom,'button','删除','remove');
      remove.onclick=()=>{pendingDelete=r.id;$('discard').showModal();};
    } else {
      add(bottom,'span',({queued:'排队中',running:'分析中',done:'已打标',error:'失败'})[r.status]||'待确认','state');
    }
    async function load(){
      if(generation!==seq||tile.dataset.loaded)return;
      tile.dataset.loaded='1';
      try {
        const blob=local?(await Drafts.get(r.id)).blob:await request('items/'+r.id+'/thumb',{asImage:true});
        if(!blob||generation!==seq)return;
        const img=add(pic,'img');
        img.alt='收藏缩略图';img.src=url(blob,remoteURLs);
      } catch {if(seq===generation)pic.textContent='缩略图暂不可用';}
    }
    if('IntersectionObserver' in window){
      const obs=new IntersectionObserver(items=>{
        if(seq!==generation)obs.disconnect();
        else if(items.some(x=>x.isIntersecting)){obs.disconnect();load();}
      });
      obs.observe(tile);
    }else load();
  }
  async function listing(which){
    const seq=draw(which), local=which==='local';
    text('list-code',local?'DRAFTS':'COLLECTION');
    text('list-title',local?'本机草稿':'已上传');
    text('list-help',local?'只保存在这台设备的当前浏览器中。打开草稿，手动上传到电脑。':'电脑上最近 30 条收藏。');
    show('empty',false);
    if(!local&&!key)return empty('配对后即可查看已上传的收藏。','连接电脑',settings);
    let rows;
    try {
      rows=local?await Drafts.all():(await request('items?limit=30')).items;
      if(!Array.isArray(rows))throw new Error('收藏列表暂不可用。');
    } catch(e){
      if(seq===generation)empty(local?localError:e.message,authInvalid?'重新配对':'重试',authInvalid?settings:()=>listing(which));
      return;
    }
    if(seq!==generation)return;
    if(local)text('count',rows.length);
    if(!rows.length)return empty(local?'本机暂时没有草稿。':'还没有上传的作品。','收一张图',()=>draw('capture'));
    rows.filter(r=>idPattern.test(r.id)).forEach(r=>card(r,local,seq));
    if(!local)await reconcile(rows,seq);
  }
  $('delete').onclick=safe(async()=>{
    $('discard').close();
    await Drafts.remove(pendingDelete);
    if(row.id===pendingDelete)clear();
    await listing('local');
  });
  $('reload').onclick=safe(()=>listing(page));
  for(const btn of document.querySelectorAll('[data-page]')){
    btn.onclick=safe(async()=>{
      if(changing||!await persisted())return;
      const target=btn.dataset.page;
      if(target==='capture'){draw('capture');editor();}
      else await listing(target);
    });
  }

  function renderTags(data){
    const tags=data.tags||{};
    $('words').replaceChildren();$('features').replaceChildren();
    const words=tags['内容'];
    if(Array.isArray(words))words.forEach(s=>add($('words'),'span',s));
    if(!$('words').childElementCount)add($('words'),'span','暂无内容词');
    for(const [name,value] of Object.entries(tags)){
      if(['内容','依据'].includes(name))continue;
      const group=add($('features'),'div');
      add(group,'dt',name);add(group,'dd',Array.isArray(value)?value.join(' · '):String(value));
    }
    show('evidence',!!tags['依据']);
    text('explain',tags['依据']||'');
    text('flags',data.flags?.length?'待核对　'+data.flags.join(' · '):'');
  }
  async function result(initial,localPhoto,back){
    resultBack=back;
    const seq=draw('result'),id=initial.id;
    const own=row.remote===id?row.id:null;
    text('remark',initial.note||'');show('my-note',!!initial.note);
    show('analysis',false);show('wait',true);show('spin',true);show('retry',false);
    show('open-view',true);
    if(localPhoto)$('result-image').src=url(localPhoto,remoteURLs);
    else request('items/'+id+'/image',{asImage:true,timeout:30000}).then(blob=>{
      if(seq===generation)$('result-image').src=url(blob,remoteURLs);
    }).catch(()=>{if(seq===generation){show('open-view',false);message('暂时无法读取原图，请稍后刷新。',true);}});
    let data=initial,delays=0;
    function problem(reason,failed=false){
      text('result-title',failed?'打标失败':'已上传，等待确认结果');text('progress',reason);
      text('detail',failed?'电脑已保存原图和笔记。':'电脑已收到图片。可重新查询或到「已上传」里查看，无需重传。');
      show('spin',false);show('retry',true);
      text('retry',failed&&own?'回到草稿':'重新查询');
      $('retry').onclick=safe(async()=>{
        if(seq!==generation)return;
        if(failed&&own)return edit(own);
        show('retry',false);
        try {
          const fresh=await lookup(id,seq,()=>text('progress','正在重新查询…'));
          if(seq===generation&&fresh)return result(fresh,localPhoto,back);
        }catch(e){if(seq===generation)problem(e.message);}
      });
    }
    while(seq===generation){
      if(data.status==='done'){
        text('result-title','打标结果');show('wait',false);show('analysis',true);
        renderTags(data);
        await reconcile([data],seq);
        return;
      }
      if(data.status==='error')return problem(data.error||'电脑打标失败。',true);
      if(delays++>180)return problem('这张图仍在等待结果。');
      text('result-title','已传到电脑');text('progress',data.status==='queued'?'正在排队':'正在提取视觉标签');
      text('detail','首张图片需要加载模型。也可以稍后在「已上传」中查看。');
      await sleep(Math.min(3500,800+delays*200));
      if(seq!==generation)return;
      try {
        data=await lookup(id,seq,()=>{
          text('progress','已上传，正在重新查询结果…');
          text('detail','进度查询暂时中断，电脑仍可能在打标。');
        });
        if(!data)return;
      }
      catch(e){if(seq===generation)problem(e.message);return;}
    }
  }
  $('return').onclick=safe(()=>resultBack==='remote'?listing('remote'):listing('local'));
  $('more').onclick=safe(async()=>{if(await persisted()){draw('capture');clear();}});
  $('upload').onclick=safe(async()=>{
    if(!picture)return alertUser('先选择一张图片。');
    if(changing)return;
    busy(true);message();
    try {
      if(!await persisted())return;
      if(!key||authInvalid){settings();return;}
      const previous=row.remote;
      if(!previous)row.remote=crypto.randomUUID();
      row.problem='';dirty=true;revision++;
      if(!await persisted())return;
      const id=row.remote,seq=generation;
      const checking=()=>text('upload-label','正在核对上传状态…');
      let out;
      try {
        if(previous){
          // An explicit click on an older draft may only need to resume polling.
          checking();
          try {out=await lookup(id,seq,checking);}
          catch(e){if(e.status!==404)throw e;}
          if(seq!==generation)return;
          if(out&&out.status!=='error')return result(out,picture,'capture');
        }
        text('upload-label','正在上传…');
        const form=new FormData();
        form.set('id',id);form.set('note',row.note);form.set('image',picture,row.name);
        try {
          out=await request('items',{body:form,timeout:60000});
          if(!receipt(out,id))throw new Error('上传回执不完整。');
        }catch(e){
          if(!uncertain(e)||!navigator.onLine)throw e;
          checking();
          out=await lookup(id,seq,checking);
          if(!out||seq!==generation)return;
        }
      }catch(e){
        // A conflict means this ID belongs to different content. Never
        // reconcile this draft against that record on a subsequent visit.
        if(e.status===409)row.remote=null;
        row.problem=uncertain(e)||e.status===404
          ?'暂时无法确认电脑是否收到图片。本机草稿已保留，请稍后查看「已上传」或手动重试。'
          :e.message+' 本机草稿已保留。';
        revision++;dirty=true;
        const stored=await save();
        alertUser(stored?row.problem:localError);
        return;
      }
      return result(out,picture,'capture');
    } finally {busy(false);text('upload-label',row.remote?'重试上传':'上传并打标');}
  });
  window.addEventListener('online',check);
  window.addEventListener('offline',()=>{network=false;health();});
  window.addEventListener('focus',()=>{check();count();});
  window.addEventListener('beforeinstallprompt',e=>{e.preventDefault();installer=e;show('install',true);});
  $('install').onclick=safe(async()=>{
    if(installer){await installer.prompt();installer=null;show('install',false);}
  });
  if('serviceWorker' in navigator){
    navigator.serviceWorker.register('/sw.js',{updateViaCache:'none'}).then(()=>navigator.serviceWorker.ready)
      .then(()=>{installed=true;health();}).catch(()=>{installed=false;health();});
  }
  clear();count();check();
  if(storageWarning)message(storageWarning,true);
  if(query.get('share')==='failed')message('分享未保存，请确认只选择了一张支持的图片，并检查本机存储空间。',true);
  const shared=query.get('draft');
  if(shared && idPattern.test(shared))safe(()=>edit(shared))();
})();
