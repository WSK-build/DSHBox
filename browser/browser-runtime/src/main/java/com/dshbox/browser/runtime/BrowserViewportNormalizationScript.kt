package com.dshbox.browser.runtime

/**
 * Document-start script that normalizes the viewport meta of a top-level page.
 *
 * The whole-page fit (`WebSettings.loadWithOverviewMode`) never shrinks a page that pins its own
 * zoom: `initial-scale`, `minimum-scale` and `user-scalable` tell the engine which scale the
 * page must keep, so a wide page overflows instead of being scaled down. Dropping those keys
 * before the first layout lets the overview scale shrink the page to its content width again.
 *
 * Everything else is left untouched: `width`, `maximum-scale` and every unknown key survive, the
 * script creates no global state, never touches the network and never writes to the DOM besides
 * the `content` attribute of a `meta[name=viewport]` element.
 */
internal const val VIEWPORT_NORMALIZATION_SCRIPT: String = """
(()=>{
  try{if(window.top!==window)return}catch(_){return}
  const doc=document;
  const dropped=['initial-scale','minimum-scale','user-scalable'];
  const isMeta=(node)=>{try{
    if(!node||node.nodeType!==1)return false;
    if((node.tagName||'').toLowerCase()!=='meta')return false;
    return (node.getAttribute('name')||'').trim().toLowerCase()==='viewport';
  }catch(_){return false}};
  const normalize=(meta)=>{try{
    if(!isMeta(meta))return;
    const content=meta.getAttribute('content');
    if(content===null)return;
    const parts=content.split(',');
    const kept=[];
    let removed=false;
    for(const part of parts){
      const trimmed=part.trim();
      if(!trimmed)continue;
      const eq=trimmed.indexOf('=');
      const key=(eq<0?trimmed:trimmed.slice(0,eq)).trim().toLowerCase();
      if(dropped.indexOf(key)>=0){removed=true;continue}
      kept.push(trimmed);
    }
    if(!removed)return;
    const next=kept.join(', ');
    if(next!==content)meta.setAttribute('content',next);
  }catch(_){}};
  const scan=(root)=>{try{
    if(!root)return;
    if(isMeta(root))normalize(root);
    if(root.querySelectorAll){
      const metas=root.querySelectorAll('meta');
      for(let i=0;i<metas.length;i++)normalize(metas[i]);
    }
  }catch(_){}};
  let observer=null;
  const stop=()=>{try{if(observer)observer.disconnect()}catch(_){}observer=null};
  const observe=(target)=>{try{
    observer=new MutationObserver((records)=>{
      for(const record of records){
        if(record.type==='attributes'){normalize(record.target);continue}
        const added=record.addedNodes;
        for(let i=0;i<added.length;i++)scan(added[i]);
      }
    });
    observer.observe(target,{childList:true,subtree:true,attributes:true,attributeFilter:['content','name']});
    return true;
  }catch(_){return false}};
  scan(doc);
  if(!observe(doc)){
    const root=doc.documentElement;
    if(root){observe(root)}else{
      const onReady=()=>{const ready=doc.documentElement;
        if(ready){doc.removeEventListener('DOMContentLoaded',onReady);observe(ready)}};
      doc.addEventListener('DOMContentLoaded',onReady);
    }
  }
  try{
    if(doc.readyState==='complete'){stop()}else{window.addEventListener('load',stop,{once:true})}
  }catch(_){}
})();
"""
