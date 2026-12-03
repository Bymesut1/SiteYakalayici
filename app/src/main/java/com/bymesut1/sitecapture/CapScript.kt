package com.bymesut1.sitecapture

object CapScript {
    val JS = """
(function(){
if(window.__CAP__)return;window.__CAP__=1;
var TOP=(window===window.top),seen={};
function once(k){if(seen[k])return false;seen[k]=1;return true}
function send(t,o){try{Cap.emit(t,JSON.stringify(o))}catch(e){}}
function cut(s,n){s=String(s==null?'':s);return s.length>n?s.slice(0,n)+' ...[+'+(s.length-n)+' kar]':s}
function abs(u){try{return new URL(u,location.href).href}catch(e){return String(u)}}
var INTR=/m3u8|\.mp4|\.mpd|https?:\/\//i;
function rec(kind,u,m,st,ct,rq,rs){try{u=abs(u);var pl=/m3u8|\.mpd/i.test(u)||/mpegurl|dash/i.test(ct);
 if(!pl&&!/json|text|xml|html|javascript/i.test(ct)&&!/api|ajax|player|source|embed|video|stream|token|play/i.test(u))return;
 if(!pl&&/\.(js|css)(\?|${'$'})/i.test(u))return;
 send('xhr',{kind:kind,frame:location.href,url:u,method:m,status:st,contentType:ct,requestBody:cut(rq,2000),response:cut(rs,pl?60000:30000)})}catch(e){}}

/* ---- fetch / XHR ---- */
var of=window.fetch;
if(of)window.fetch=function(i,o){var u=(typeof i==='string')?i:(i&&i.url)||'';var m=(o&&o.method)||(i&&i.method)||'GET';var b=(o&&typeof o.body==='string')?o.body:'';
var p=of.apply(this,arguments);
p.then(function(r){try{var ct=r.headers.get('content-type')||'';
 if(/video|audio|image|octet|font/i.test(ct)&&!/m3u8|mpd/i.test(u))return;
 r.clone().text().then(function(t){rec('fetch',u,m,r.status,ct,b,t)}).catch(function(){})}catch(e){}}).catch(function(){});
return p};
var xo=XMLHttpRequest.prototype.open,xs=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){this.__c={m:m,u:u,b:''};return xo.apply(this,arguments)};
XMLHttpRequest.prototype.send=function(b){var x=this;if(x.__c&&typeof b==='string')x.__c.b=b;
x.addEventListener('loadend',function(){try{var c=x.__c||{};var ct=x.getResponseHeader('content-type')||'';
 if(/video|audio|image|octet|font/i.test(ct))return;
 if(x.responseType!==''&&x.responseType!=='text')return;
 rec('xhr',c.u,c.m,x.status,ct,c.b,x.responseText)}catch(e){}});
return xs.apply(this,arguments)};

/* ---- cozme / sifre cozme kancalari ---- */
function dec(via,o){o.via=via;o.frame=location.href;send('decode',o)}
var oa=window.atob;
window.atob=function(s){var r=oa.apply(this,arguments);try{if(INTR.test(r)||/file|source|iframe|key/i.test(r)){if(r.length<30000&&once('ab'+String(s).slice(0,80)))dec('atob',{input:cut(s,400),output:cut(r,4000)})}}catch(e){}return r};
var jp=JSON.parse;
JSON.parse=function(t){var r=jp.apply(this,arguments);try{if(typeof t==='string'&&t.length<80000&&/m3u8|\.mp4|\.mpd|"file"|"sources?"|embed|iframe|"url"|"link"|\.vtt|\.srt/i.test(t)&&once('jp'+t.length+t.slice(0,60)))dec('JSON.parse',{data:cut(t,8000)})}catch(e){}return r};
var dc=window.decodeURIComponent;
window.decodeURIComponent=function(s){var r=dc.apply(this,arguments);try{if(r!==s&&r.length>30&&r.length<30000&&INTR.test(r)&&once('dc'+r.slice(0,80)))dec('decodeURIComponent',{input:cut(s,300),output:cut(r,4000)})}catch(e){}return r};
if(window.unescape){var ue=window.unescape;window.unescape=function(s){var r=ue.apply(this,arguments);try{if(r!==s&&r.length>30&&r.length<30000&&INTR.test(r)&&once('ue'+r.slice(0,80)))dec('unescape',{input:cut(s,300),output:cut(r,4000)})}catch(e){}return r}}
if(window.TextDecoder){var td=TextDecoder.prototype.decode;TextDecoder.prototype.decode=function(){var r=td.apply(this,arguments);try{if(typeof r==='string'&&r.length>30&&r.length<80000&&INTR.test(r)&&once('td'+r.slice(0,80)))dec('TextDecoder',{output:cut(r,6000)})}catch(e){}return r}}
var OF=window.Function;
window.Function=function(){try{var a=[].slice.call(arguments);var body=a[a.length-1];if(typeof body==='string'&&body.length>40&&/m3u8|\.mp4|sources|atob|eval|player|file/i.test(body)&&once('fn'+body.length+body.slice(0,50)))dec('new Function',{code:cut(body,20000)})}catch(e){}return OF.apply(this,arguments)};
window.Function.prototype=OF.prototype;
var dw=document.write;
document.write=function(){try{var h=[].join.call(arguments,'');if(h.length>20&&once('dw'+h.slice(0,80)))dec('document.write',{html:cut(h,8000)})}catch(e){}return dw.apply(this,arguments)};
var cu=URL.createObjectURL;
URL.createObjectURL=function(o){var r=cu.apply(this,arguments);try{dec('createObjectURL',{blob:r,type:(o&&o.type)||String(o)})}catch(e){}return r};
var WS=window.WebSocket;
if(WS){window.WebSocket=function(u,p){var w=p?new WS(u,p):new WS(u);try{dec('WebSocket',{url:String(u)});w.addEventListener('message',function(e){try{if(typeof e.data==='string'&&once('ws'+e.data.slice(0,60)))dec('WebSocket.message',{data:cut(e.data,4000)})}catch(x){}})}catch(x){}return w};window.WebSocket.prototype=WS.prototype;['CONNECTING','OPEN','CLOSING','CLOSED'].forEach(function(k){window.WebSocket[k]=WS[k]})}
addEventListener('message',function(e){try{var d=typeof e.data==='string'?e.data:JSON.stringify(e.data);if(d&&d.length<30000&&once('pm'+d.slice(0,80)))dec('postMessage',{origin:e.origin,data:cut(d,5000)})}catch(x){}},true);
document.addEventListener('submit',function(e){try{var f=e.target;var fd={};[].forEach.call(f.elements,function(i){if(i.name)fd[i.name]=i.value});dec('form.submit',{action:f.action,method:f.method,fields:JSON.stringify(fd)})}catch(x){}},true);
document.addEventListener('play',function(e){try{var v=e.target;send('video',{frame:location.href,tag:'PLAY OLAYI',src:v.currentSrc||v.src||'',poster:v.poster||''})}catch(x){}},true);
var wo=window.open;
window.open=function(u){try{send('open',{frame:location.href,url:String(u)})}catch(e){}return wo.apply(this,arguments)};
if(window.crypto&&crypto.subtle){
 var sub=crypto.subtle;
 var hex=function(b){try{var u=(b instanceof ArrayBuffer)?new Uint8Array(b):new Uint8Array(b.buffer,b.byteOffset,b.byteLength);return [].map.call(u,function(x){return ('0'+x.toString(16)).slice(-2)}).join('')}catch(e){return ''}};
 var sd=sub.decrypt;
 sub.decrypt=function(alg,key,data){var p=sd.apply(this,arguments);try{p.then(function(out){try{var txt='';try{txt=new TextDecoder().decode(out)}catch(e){}
  dec('subtle.decrypt',{algorithm:JSON.stringify(alg,function(k,v){return(v&&v.byteLength!==undefined)?'hex:'+hex(v):v}),dataLength:data.byteLength,outputText:cut(txt,8000),outputHex:cut(hex(out),200)})}catch(e){}}).catch(function(){})}catch(e){}return p};
 var ik=sub.importKey;
 sub.importKey=function(fmt,kd,alg){try{dec('subtle.importKey',{format:fmt,keyData:(fmt==='raw'&&kd)?hex(kd):cut(JSON.stringify(kd),500),algorithm:JSON.stringify(alg)})}catch(e){}return ik.apply(this,arguments)};
}
function hookLibs(){
 var C=window.CryptoJS;
 if(C&&C.AES&&!C.__h){C.__h=1;
  ['decrypt','encrypt'].forEach(function(n){var f=C.AES[n];C.AES[n]=function(m,k,cfg){var r=f.apply(this,arguments);try{var out='';try{out=(n==='decrypt')?r.toString(C.enc.Utf8):r.toString()}catch(e){}
   dec('CryptoJS.AES.'+n,{message:cut(typeof m==='string'?m:(m&&m.toString?m.toString():''),2000),key:cut(typeof k==='string'?k:(k&&k.toString?k.toString():''),300),iv:(cfg&&cfg.iv)?cut(cfg.iv.toString(),100):'',output:cut(out,8000)})}catch(e){}return r}})}
 if(window.Hls&&Hls.prototype&&!Hls.__h){Hls.__h=1;var ls=Hls.prototype.loadSource;Hls.prototype.loadSource=function(u){dec('Hls.loadSource',{url:String(u)});return ls.apply(this,arguments)}}
}

/* ---- sayfa/player anlik goruntusu ---- */
function navmap(d){try{
 var nm={url:location.href};
 nm.navLinks=[].slice.call(d.querySelectorAll('nav a,header a,.menu a,[class*=menu i] a'),0,150).map(function(a){return cut((a.innerText||'').trim(),30)+' -> '+a.href});
 nm.allHeadings=[].slice.call(d.querySelectorAll('h1,h2,h3,h4'),0,250).map(function(h){var a=h.closest('a')||h.querySelector('a');return '['+h.tagName+'.'+h.className+'] '+cut((h.innerText||'').trim(),80)+(a?' -> '+a.href:'')});
 nm.headingBlocks=[].slice.call(d.querySelectorAll('h2,h3'),0,50).map(function(h){var p=h.parentElement;var ls=p?p.querySelectorAll('a[href]'):[];return cut((h.innerText||'').trim(),60)+' | ust='+(p?p.tagName+'.'+p.className:'')+' | link sayisi='+ls.length+(ls[0]?' | ilk='+ls[0].href:'')});
 var gl={},gArr=[];
 [].forEach.call(d.querySelectorAll('a[href]'),function(a){var hr=a.getAttribute('href')||'';if(/kategori|category|genre|\/tur|tür|turu|\/tag|yil|yıl|ulke|ülke|dizi-turu|film-turu|\/(filmler|diziler|animeler|dizi|film|anime)\/?${'$'}/i.test(hr)&&!gl[a.href]){gl[a.href]=1;gArr.push(cut((a.innerText||'').trim(),40)+' -> '+a.href)}});
 nm.genreLinks=gArr.slice(0,400);
 var ps={};
 [].forEach.call(d.querySelectorAll('a[href]'),function(a){try{var u=new URL(a.href);if(u.host!==location.host)return;var seg=u.pathname.split('/')[1]||'/';var e=ps[seg]||(ps[seg]={n:0,ex:a.href});e.n++}catch(x){}});
 nm.pathSummary=Object.keys(ps).sort(function(a,b){return ps[b].n-ps[a].n}).slice(0,50).map(function(k){return '/'+k+'  ('+ps[k].n+')  ornek: '+ps[k].ex});
 send('navmap',nm)}catch(e){}}

function snap(reason){try{
 var d=document;
 if(!TOP&&!/player|video|jw|hls|m3u8|source|file/i.test(d.documentElement.innerHTML))return;
 if(reason.indexOf('click')<0&&!once('s'+reason+location.href))return;
 var o={reason:reason,url:location.href,isTopFrame:TOP,title:d.title,referrer:d.referrer,userAgent:navigator.userAgent,cookie:cut(d.cookie,1500)};
 try{o.localStorage=cut(JSON.stringify(localStorage),2000);o.sessionStorage=cut(JSON.stringify(sessionStorage),2000)}catch(e){}
 o.globals=['jwplayer','videojs','Hls','Playerjs','Clappr','Plyr','flowplayer','DPlayer','shaka','dashjs','CryptoJS','sjcl','forge','player','playerInstance','sources','config'].filter(function(k){return typeof window[k]!=='undefined'});
 var pc=[];
 try{if(window.jwplayer){var jw=jwplayer();if(jw&&jw.getConfig)pc.push('jwplayer.getConfig: '+cut(JSON.stringify(jw.getConfig()),8000));if(jw&&jw.getPlaylist)pc.push('jwplayer.getPlaylist: '+cut(JSON.stringify(jw.getPlaylist()),8000))}}catch(e){}
 try{if(window.videojs&&videojs.getPlayers){var ps=videojs.getPlayers();for(var id in ps){var p=ps[id];if(p&&p.currentSources)pc.push('videojs['+id+'].currentSources: '+cut(JSON.stringify(p.currentSources()),4000))}}}catch(e){}
 try{if(window.player&&typeof window.player==='object')pc.push('window.player: '+cut(JSON.stringify(window.player),4000))}catch(e){}
 o.playerConfigs=pc;
 var gv=[];
 try{var skip=/^(window|self|document|location|top|parent|frames|opener|history|navigator|screen|performance|localStorage|sessionStorage|Cap|name|length|closed|status|origin|crypto|caches|indexedDB|speechSynthesis|visualViewport|customElements|external|event|chrome|styleMedia|menubar|toolbar|statusbar|scrollbars|personalbar|locationbar|devicePixelRatio|innerWidth|innerHeight|outerWidth|outerHeight|screenX|screenY|screenLeft|screenTop|pageXOffset|pageYOffset|scrollX|scrollY|isSecureContext|crossOriginIsolated|clientInformation|trustedTypes|navigation|launchQueue|cookieStore)${'$'}/;
  Object.keys(window).forEach(function(k){if(gv.length>=40||skip.test(k)||/^(on|webkit|__)/.test(k))return;var v=window[k],t=typeof v;if(t==='function'||t==='undefined')return;var s;try{s=(t==='string')?v:JSON.stringify(v)}catch(e){return}if(!s)return;
   if(/player|config|source|video|hls|jw|embed|stream|token|key|file|url|data/i.test(k)||INTR.test(s))gv.push(k+' = '+cut(s,1500))})}catch(e){}
 o.globalVars=gv;
 o.iframes=[].map.call(d.querySelectorAll('iframe'),function(f){return {src:f.src||f.getAttribute('data-src'),id:f.id,class:f.className,allow:f.getAttribute('allow')}});
 o.videos=[].map.call(d.querySelectorAll('video'),function(v){return {src:v.src,currentSrc:v.currentSrc,poster:v.poster}});
 o.trackTags=[].map.call(d.querySelectorAll('track'),function(t){return {src:t.src,kind:t.kind,srclang:t.srclang,label:t.label,isDefault:t.default}});
 o.scripts=[].map.call(d.querySelectorAll('script[src]'),function(s){return s.src});
 var kw=/m3u8|\.mp4|sources|player|file\s*:|atob|eval\(|hls|jwplayer|videojs|token|embed|ajax|fetch\(|XMLHttp|decrypt|AES|CryptoJS|\.vtt|\.srt|subtitle|altyazi/i;
 o.inlineScripts=[].filter.call(d.querySelectorAll('script:not([src])'),function(s){return kw.test(s.textContent)}).slice(0,20).map(function(s){return cut(s.textContent,20000)});
 o.playerElements=[].slice.call(d.querySelectorAll('[class*=player i],[id*=player i],[class*=jw-],[class*=plyr],[class*=video-js],[class*=vjs]'),0,6).map(function(e){return cut(e.outerHTML,1000)});
 o.sourceButtons=[].slice.call(d.querySelectorAll('[class*=source i],[class*=server i],[class*=kaynak i],[class*=alternatif i],[class*=tab i],[class*=lang i],[data-src],[data-embed],[data-url],[data-id],[data-link]'),0,30).map(function(e){return cut(e.outerHTML,500)});
 o.forms=[].map.call(d.forms,function(f){return {action:f.action,method:f.method,inputs:[].map.call(f.elements,function(i){return i.name+':'+i.type}),html:cut(f.outerHTML,600)}});
 o.searchInputs=[].slice.call(d.querySelectorAll('input[type=search],input[name=s],input[name=q],input[name*=search i],input[name*=ara i]'),0,4).map(function(e){return cut(e.outerHTML,300)});
 var meta={};[].forEach.call(d.querySelectorAll('meta[property^=og],meta[name=description]'),function(m){meta[m.getAttribute('property')||m.name]=cut(m.content,300)});o.meta=meta;
 o.jsonLd=[].map.call(d.querySelectorAll('script[type="application/ld+json"]'),function(s){return cut(s.textContent,2500)}).slice(0,3);
 if(TOP){
  var g={};[].forEach.call(d.querySelectorAll('a'),function(a){if(!a.querySelector('img'))return;var p=a.parentElement;var k=(p?p.tagName+'.'+p.className:'')+'|'+a.className;(g[k]=g[k]||[]).push(a)});
  var best=null;for(var k in g){if(!best||g[k].length>g[best].length)best=k}
  if(best){o.cardGroup=best;o.cardCount=g[best].length;o.cardSample=g[best].slice(0,3).map(function(a){return cut((a.parentElement||a).outerHTML,2000)})}
  o.pagination=[].slice.call(d.querySelectorAll('[class*=pagina i] a,.page-numbers,[class*=next i],[rel=next]'),0,6).map(function(e){return cut(e.outerHTML,300)});
  navmap(d);
 }
 if(once('h'+location.href))o.renderedHtml=cut(d.documentElement.outerHTML,TOP?200000:150000);
 send('snap',o)}catch(e){}}

document.addEventListener('click',function(e){try{var t=e.target;var a=(t.closest&&t.closest('a,button,[onclick],li'))||t;
 send('click',{frame:location.href,isTopFrame:TOP,tag:t.tagName,text:cut((a.innerText||'').trim(),80),href:a.href||'',html:cut(a.outerHTML,600)});
 setTimeout(function(){snap('click+1.5s')},1500);setTimeout(function(){snap('click+4s')},4000);setTimeout(function(){snap('click+9s')},9000)}catch(x){}},true);

var lastUrl=location.href;
setInterval(function(){try{
 hookLibs();
 [].forEach.call(document.querySelectorAll('video,video source,audio'),function(v){var s=v.currentSrc||v.src;if(s&&once('v'+s))send('video',{frame:location.href,tag:v.tagName,src:s,poster:v.poster||''})});
 [].forEach.call(document.querySelectorAll('track'),function(t){var s=t.src||t.getAttribute('src')||'';if(s&&once('t'+s))send('subtitle',{frame:location.href,src:s,kind:t.kind,srclang:t.srclang,label:t.label,isDefault:t.default})});
 [].forEach.call(document.querySelectorAll('iframe'),function(f){var s=f.src||f.getAttribute('data-src')||'';if(s&&once('f'+s))send('iframe',{page:location.href,src:s,html:cut(f.outerHTML,400)})});
 if(location.href!==lastUrl){lastUrl=location.href;setTimeout(function(){snap('urlchange')},2000)}
}catch(e){}},700);

addEventListener('load',function(){setTimeout(function(){snap('load')},2500);setTimeout(function(){snap('load+8s')},8000)});
})();
"""
}
