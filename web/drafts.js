/* Shared by the offline page and the installed app's Web Share Target. */
'use strict';
self.Drafts = (() => {
  const MB = 1024 * 1024;
  let conn;
  function db() {
    if (!conn) conn = new Promise((resolve, reject) => {
      const req = indexedDB.open('tag-it-capture', 1);
      req.onupgradeneeded = () => {
        req.result.createObjectStore('entries', {keyPath:'id'});
        req.result.createObjectStore('images');
      };
      req.onerror = () => reject(req.error);
      req.onsuccess = () => {
        const handle = req.result;
        handle.onversionchange = () => { handle.close(); conn = null; };
        resolve(handle);
      };
    }).catch(e => { conn=null; throw e; });
    return conn;
  }
  async function txn(write, op) {
    const handle = await db();
    return new Promise((resolve, reject) => {
      const t=handle.transaction(['entries','images'], write?'readwrite':'readonly');
      const entries=t.objectStore('entries'), images=t.objectStore('images');
      let result;
      t.oncomplete=()=>resolve(typeof result==='function'?result():result);
      t.onabort=()=>reject(t.error || new Error('草稿存储失败'));
      try { result=op(entries,images); } catch(e){ t.abort(); reject(e); }
    });
  }
  function create() {
    return {id:crypto.randomUUID(), remote:null, name:'', note:'', updated:Date.now(), problem:''};
  }
  async function prepare(file) {
    if (!file || !file.size || file.size>16*MB) throw new Error('请选择 16 MB 以内的单张图片。');
    // Materialize bytes, so a moved/deleted source file cannot break a saved draft.
    const buffer=await file.arrayBuffer(), bytes=new Uint8Array(buffer);
    const starts=(offset,...prefix)=>prefix.every((x,i)=>bytes[offset+i]===x);
    let type;
    if(starts(0,255,216,255)) type='image/jpeg';
    else if(starts(0,137,80,78,71,13,10,26,10)) type='image/png';
    else if(starts(0,82,73,70,70) && starts(8,87,69,66,80)) type='image/webp';
    else if(starts(0,66,77)) type='image/bmp';
    else throw new Error('暂时支持 JPG、PNG、WEBP 或 BMP。');
    return new Blob([buffer],{type});
  }
  function save(entry, blob) {
    const row={...entry};
    return txn(true,(entries,images)=>{
      entries.put(row);
      if(blob) images.put(blob,row.id);
    });
  }
  async function shared(file){
    const blob=await prepare(file);
    const row={...create(),name:file.name || '分享的图片'};
    await save(row,blob);
    return row.id;
  }
  function remove(id, expectedRemote){
    return txn(true,(entries,images)=>{
      const req=entries.get(id);
      req.onsuccess=()=>{
        if(!req.result || (expectedRemote && req.result.remote!==expectedRemote)) return;
        entries.delete(id);
        images.delete(id);
      };
    });
  }
  function get(id){
    return txn(false,(entries,images)=>{
      const row=entries.get(id), blob=images.get(id);
      return ()=>({row:row.result,blob:blob.result});
    });
  }
  function all(){
    return txn(false,entries=>{
      const req=entries.getAll();
      return ()=>req.result.sort((a,b)=>b.updated-a.updated);
    });
  }
  return Object.freeze({create,prepare,save,shared,remove,get,all});
})();
