// node --test tests/web-state.test.cjs
// Drive the actual page handlers with an in-memory draft store and scripted HTTP.
'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {join}=require('node:path');
const vm=require('node:vm');
const code=readFileSync(join(__dirname,'../web/app.js'),'utf8');
const id='10000000-0000-4000-8000-000000000001';
const other='10000000-0000-4000-8000-000000000002';
const done={id,status:'done',tags:{内容:['云'],用色:'蓝'}};
const unrelated={...done,id:other};
const queued={id,status:'queued'};
const post='POST /api/items', detail='GET /api/items/'+id, recent='GET /api/items?limit=30';
const fail=()=>{throw new TypeError('connection interrupted');};
const http=(status,body={})=>()=>Response.json(body,{status});
const missing=http(404,{error:'没有找到这条记录。'});
const gateway=http(502);

function element(){
  return {
    children:[],dataset:{},hidden:false,value:'',textContent:'',classList:{toggle(){}},
    append(child){this.children.push(child);},
    replaceChildren(){this.children=[];},
    get childElementCount(){return this.children.length;},
    setAttribute(name,value){this[name]=value;},
    removeAttribute(name){delete this[name];}
  };
}
function browser(...steps){
  const elements=new Map(), store=new Map(), calls=[], posts=[];
  const $=name=>{
    if(!elements.has(name))elements.set(name,element());
    return elements.get(name);
  };
  const nav=['capture','local','remote'].map(page=>{
    const button=$('nav-'+page);
    button.dataset.page=page;
    return button;
  });
  let next=0;
  const Drafts={
    create:()=>({id:String(++next),remote:null,name:'',note:'',problem:''}),
    prepare:async()=>new Blob(['test'],{type:'image/png'}),
    async save(row,blob){store.set(row.id,{row:{...row},blob:blob||store.get(row.id)?.blob});},
    async all(){return Array.from(store.values(),({row})=>({...row}));},
    async get(key){return store.get(key);},
    async remove(key,expected){
      if(!expected||store.get(key)?.row.remote===expected)store.delete(key);
    }
  };
  const fetch=async(path,options)=>{
    if(path==='/api/health')return Response.json({ok:true});
    if(path.endsWith('/thumb')||path.endsWith('/image'))return new Response(new Blob([],{type:'image/jpeg'}));
    calls.push(options.method+' '+path);
    if(options.body)posts.push(options.body.get('id'));
    const step=steps.shift();
    if(typeof step==='function')return step();
    if(!step)throw new Error('unexpected request');
    return Response.json(step);
  };
  const navigator={onLine:true};
  const events={};
  vm.runInNewContext(code,{
    navigator,location:{hash:'',search:''},localStorage:{getItem:()=>'test'},
    window:{scrollTo(){},addEventListener(name,fn){events[name]=fn;}},
    document:{
      getElementById:$,createElement:element,querySelector:$,addEventListener(){},
      querySelectorAll:q=>q==='[data-page]'||q==='nav button'?nav:[]
    },
    URL,URLSearchParams,AbortController,FormData,DOMException,TypeError,
    crypto:{randomUUID:()=>id},Drafts,fetch,
    setTimeout(fn,ms){if(ms<4500)queueMicrotask(fn);},clearTimeout(){}
  },{filename:'app.js'});
  const upload=()=>$('upload').onclick();
  async function send(){
    await $('file').onchange({target:{files:[{name:'test.png'}]}});
    $('note').value='test note';
    $('note').oninput();
    await upload();
  }
  function success(){
    assert.equal($('result-title').textContent,'打标结果',$('message').textContent);
    assert.equal($('analysis').hidden,false);
    assert.equal($('words').children[0].textContent,'云');
    assert.equal(store.size,0);
    assert.deepEqual(posts,[id]);
  }
  return {$,calls,posts,store,send,upload,success,navigator,events};
}

test('dropped POST receipt resumes the same queued job without uploading twice',async()=>{
  const b=browser(fail,queued,{id,status:'running'},done);
  await b.send();
  b.success();
  assert.deepEqual(b.calls,[post,detail,detail,detail]);
});
test('an invalid receipt and a transient detail error both recover by ID',async()=>{
  const b=browser(()=>new Response('invalid',{status:202}),gateway,done);
  await b.send();
  b.success();
  assert.deepEqual(b.calls,[post,detail,detail]);
});
test('an unrelated receipt cannot replace the matching result in the list',async()=>{
  const b=browser(unrelated,fail,gateway,missing,{items:[unrelated,done]});
  await b.send();
  b.success();
  assert.deepEqual(b.calls,[post,detail,detail,detail,recent]);
});
test('unconfirmed upload keeps the image and note, explicit retry checks first',async()=>{
  const b=browser(fail,fail,fail,fail,{items:[unrelated]},done);
  await b.send();
  assert.equal(b.$('capture').hidden,false);
  assert.match(b.$('message').textContent,/无法确认.*本机草稿已保留/);
  const draft=[...b.store.values()][0];
  assert.equal(draft.row.remote,id);
  assert.equal(draft.row.note,'test note');
  assert.equal(await draft.blob.text(),'test');
  assert.deepEqual(b.calls,[post,detail,detail,detail,recent]);
  await b.upload();
  b.success();
  assert.equal(b.calls.at(-1),detail);
});
test('known acceptance with interrupted progress offers a read-only retry',async()=>{
  const b=browser(http(202,queued),gateway,fail,fail,fail,done);
  await b.send();
  assert.equal(b.$('result-title').textContent,'已上传，等待确认结果');
  assert.equal(b.$('retry').textContent,'重新查询');
  assert.equal(b.store.size,1);
  await b.$('retry').onclick();
  b.success();
  assert.deepEqual(b.calls,[post,detail,detail,detail,recent,detail]);
});
test('only an explicit tagging error is displayed as failure',async()=>{
  const b=browser(queued,{id,status:'error',error:'分析失败'});
  await b.send();
  assert.equal(b.$('result-title').textContent,'打标失败');
  assert.equal(b.$('retry').textContent,'回到草稿');
  assert.equal(b.store.size,1);
  assert.deepEqual(b.calls,[post,detail]);
});
test('definite rejection is shown immediately and leaves the local draft intact',async()=>{
  const b=browser(http(401));
  await b.send();
  assert.match(b.$('message').textContent,/重新配对/);
  assert.equal(b.store.size,1);
  assert.deepEqual(b.calls,[post]);
});
test('an explicit ID conflict cannot reconcile a different image',async()=>{
  const b=browser(http(409,{error:'编号冲突'}),{items:[done]});
  await b.send();
  assert.match(b.$('message').textContent,/编号冲突/);
  await b.$('nav-remote').onclick();
  assert.equal(b.store.size,1);
  const draft=[...b.store.values()][0];
  assert.equal(draft.row.remote,null);
  assert.equal(await draft.blob.text(),'test');
  assert.deepEqual(b.calls,[post,recent]);
});
test('reconnection sends nothing, opening the collection reconciles completed IDs only',async()=>{
  const b=browser(fail,{items:[done,{id:other,status:'running'}]});
  b.navigator.onLine=false;
  await b.send();
  assert.equal(b.store.size,1);
  b.store.set('pending',{row:{id:'pending',remote:other}});
  b.navigator.onLine=true;
  await b.events.online();
  assert.deepEqual(b.calls,[post]);
  await b.$('nav-remote').onclick();
  assert.deepEqual(b.calls,[post,recent]);
  assert.deepEqual([...b.store.keys()],['pending']);
  assert.equal(b.$('preview').hidden,true);
});
test('a changed note breaks the old association and survives list refresh',async()=>{
  const b=browser(fail,{items:[done]});
  b.navigator.onLine=false;
  await b.send();
  b.$('note').value='edited';
  b.$('note').oninput();
  b.navigator.onLine=true;
  await b.$('nav-remote').onclick();
  const draft=[...b.store.values()][0];
  assert.equal(draft.row.note,'edited');
  assert.equal(draft.row.remote,null);
  assert.deepEqual(b.calls,[post,recent]);
});
test('a missing entry can be submitted manually under the original ID',async()=>{
  const b=browser(fail,missing,missing,missing,{items:[]},done);
  b.navigator.onLine=false;
  await b.send();
  assert.deepEqual(b.calls,[post]);
  b.navigator.onLine=true;
  await b.upload();
  assert.deepEqual(b.calls,[post,detail,detail,detail,recent,post]);
  assert.deepEqual(b.posts,[id,id]);
  assert.equal(b.store.size,0);
});
