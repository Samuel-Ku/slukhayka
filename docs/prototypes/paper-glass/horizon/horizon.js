const $ = s=>document.querySelector(s)
const all = s=>[...document.querySelectorAll(s)]
Object.assign(icons,{
moon:'<path d="M20.8 14.4A9.2 9.2 0 0 1 9.6 3.2a9.2 9.2 0 1 0 11.2 11.2Z"/><path d="M17 3v6m-3-3h6"/>',
list:'<path d="M9 5h12M9 12h12M9 19h12M3 5h1M3 12h1M3 19h1"/>',
previous:'<path fill="currentColor" d="M5 5v14m14-13L8 12l11 6Z"/>',
next:'<path fill="currentColor" d="M19 5v14M5 6l11 6-11 6Z"/>',
bookmark:'<path d="M5 5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v16l-7-4.6L5 21Z"/>'
})
all('[data-icon]').forEach(n=>n.innerHTML=icon(n.dataset.icon))
for(const [id,n] of [['back',15],['forward',30]]){
 $('[data-do='+id+']').innerHTML='<svg viewBox="0 0 32 32" aria-hidden="true"><path transform="'+(n===30?'translate(32 0) scale(-1 1)':'')+'" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" d="M14 2 9 6l5 4M10 6a12 12 0 1 1-5 8"/><text x="16.5" y="21.5" text-anchor="middle" fill="currentColor" font-size="11.5" font-weight="650">'+n+'</text></svg>'
}
const books=[
 ['dune','Дюна','Френк Герберт',12,48,1102,2760,'#ffb27b'],
 ['trochy','Трохи ненависті','Джо Аберкромбі',30,68,728,2579,'#b7b7ff'],
 ['vidma','Відьма на вимогу','Неба Крайчик',5,17,305,913,'#ffca91'],
 ['problema','Проблема з миром','Джо Аберкромбі',14,54,377,1199,'#f3bf97'],
 ['shchur','Щур','Сергій Оріанець',20,27,403,1288,'#c5dcd5'],
 ['ispyt','Іспит','Сергій Оріанець',7,18,402,764,'#fff09c'],
 ['vkrady','Вкради мене… Зараз!','Сергій Оріанець',2,5,135,660,'#ffc4ac']
].map(([id,title,author,ch,count,pos,len,color])=>({id,title,author,ch,count,pos,len,color,marks:[],src:id==='dune'?'dune.png':'../../2026-ui-refresh/assets/covers/'+id+'.webp'}))
const cover=b=>b.tile!==undefined?`<div class="book painted"><img class="t${b.tile}" src="${b.src}" alt=""><strong>${b.title}</strong><small>${b.author}</small></div>`:'<div class="book"><img src="'+b.src+'" alt="">'+(b.id==='dune'?'<strong>Дюна</strong><small>Френк Герберт</small>':'')+'</div>'
const percent=b=>Math.round((b.ch-1+b.pos/b.len)/b.count*100)
const time=t=>Math.floor(t/60)+':'+String(Math.floor(t%60)).padStart(2,'0')
const dialog=$('dialog'),seek=$('#seek'),menu=$('#options')
let current=books[0],playing=false,rate=1,until=0,stopAtEnd=false,toastId
const row=b=>'<button class="row" aria-label="'+b.title+', '+b.author+', '+percent(b)+'%" data-do="select" data-value="'+b.id+'">'+cover(b)+'<div><strong>'+b.title+'</strong><small>'+b.author+'</small><span class="track" aria-label="'+percent(b)+'%"><i style="width:'+percent(b)+'%"></i></span></div></button>'
function notice(text){clearTimeout(toastId);$('#toast').textContent=text;toastId=setTimeout(()=>$('#toast').textContent='',1900)}
function plot(){
 const n=Math.floor($('.wave').clientWidth/5.6)
 let x=current.ch*97+current.len
 const rand=()=>((x=x*16807%2147483647)/2147483647)
 $('#bars').innerHTML=Array.from({length:n},(_,i)=>{
 const h=10+Math.abs(Math.sin(i*.235+1.4)*.52+Math.sin(i*.43)*.23+Math.cos(i*.088)*.23)*(43+rand()*53)+rand()*13
 return '<b style="height:'+Math.min(96,h)+'%"></b>'
 }).join('')
 progress()
}
function progress(){
 const {pos,len,ch,count,marks}=current
 const ratio=pos/len
 $('#chapter').textContent='Розділ '+ch+' з '+count
 $('#total').textContent=percent(current)+'% книжки'
 $('#elapsed').textContent=time(pos)
 $('#remaining').textContent='−'+time(Math.ceil(len-pos))
 $('.wave').style.setProperty('--progress',ratio*100+'%')
 const bars=all('#bars b')
 bars.forEach((bar,i)=>bar.classList.toggle('past',i<ratio*bars.length))
 refreshMini();seek.value=pos;seek.setAttribute('aria-valuetext',time(pos)+' із '+time(len))
 const marked=marks.some(m=>m.ch===ch&&m.pos===Math.floor(pos))
 const mark=$('[data-do=mark]')
 mark.setAttribute('aria-pressed',marked);mark.setAttribute('aria-label',marked?'Прибрати закладку':'Додати закладку')
 $('[data-do=prev]').disabled=ch===1
 $('[data-do=next]').disabled=ch===count
}
function controls(){
 $('#play').innerHTML=icon(playing?'pause':'play',38)
 $('#play').setAttribute('aria-pressed',playing)
 $('#play').setAttribute('aria-label',playing?'Пауза':'Слухати')
 $('#rate').textContent=String(rate).replace('.',',')+'×'
 $('[data-do=speed]').setAttribute('aria-label','Швидкість '+rate+'×')
 $('#timer').textContent=stopAtEnd?'До кінця':until?Math.ceil((until-Date.now())/60000)+' хв':'Таймер'
 $('[data-do=timer]').setAttribute('aria-pressed',!!until||stopAtEnd)
}
function render(){
 document.documentElement.style.setProperty('--accent',current.color)
 $('.light img').src=current.src
 $('.light img').className=current.tile===undefined?'':'t'+current.tile
 $('#cover').innerHTML=cover(current)
 $('#full h1').textContent=current.title;$('#full h1').classList.toggle('long',current.title.length>10)
 $('#author').textContent=current.author
 $('#queue').innerHTML=catalog.filter(b=>b!==current).slice(0,4).map(row).join('')
 seek.max=current.len;plot();controls()
}
function panel(title,body){
 $('#heading').textContent=title;menu.innerHTML=body;dialog.dataset.view=title
 if(!dialog.open)dialog.showModal()
 dialog.scrollTop=0
}
function option(id,value,label,selected=false){
 return '<button data-do="'+id+'" data-value="'+value+'">'+label+(selected?icon('check'):'')+'</button>'
}
function chapter(ch,pos=0){
 current.ch=ch;current.pos=pos;plot()
}
function toggleMark(){
 const {marks,ch}=current,pos=Math.floor(current.pos)
 const i=marks.findIndex(m=>m.pos===pos&&m.ch===ch)
 if(i<0)marks.push({ch,pos});else marks.splice(i,1)
 notice(i<0?'Закладку додано · '+time(pos):'Закладку прибрано');progress()
}
document.addEventListener('click',e=>{
 const button=e.target.closest('button')
 if(!button?.dataset.do)return
 const {do:id,value:v}=button.dataset
 const b=current
 switch(id){
 case 'menu':return panel('Керування',option('marks','','Закладки · '+b.marks.length)+option('library','','Мої книги')+option('search','','Пошук')+option('timer','','Таймер сну'))
 case 'marks':return panel('Закладки',b.marks.map((m,i)=>option('jump',i,'Розділ '+m.ch+' · '+time(m.pos))).join('')||'<p>Натисніть значок закладки біля назви, щоб зберегти місце.</p>')
 case 'jump':chapter(b.marks[v].ch,b.marks[v].pos);break
 case 'mark':toggleMark();break
 case 'speed':return panel('Швидкість',[.75,1,1.25,1.5,1.75,2].map(n=>option('rate',n,String(n).replace('.',',')+'×',n===rate)).join(''))
 case 'rate':rate=+v;break
 case 'timer':return panel('Таймер сну',
 '<div class="night"><div></div><strong>'+(stopAtEnd?'До кінця розділу':until?Math.ceil((until-Date.now())/60000)+' хв':'Коли зупинити?')+'</strong></div>'+
 '<div class="presets">'+[15,30,45,60].map(n=>option('minutes',n,n+' хв')).join('')+'</div>'+
 option('chapterEnd','','До кінця розділу')+(until||stopAtEnd?option('minutes',0,'Вимкнути таймер'):''))
 case 'chapterEnd':until=0;stopAtEnd=true;notice('До кінця розділу');break
 case 'minutes':stopAtEnd=false;until=+v?Date.now()+v*60000:0;notice(until?'Таймер · '+v+' хв':'Таймер вимкнено');break
 case 'chapters':
 panel('Розділи',Array.from({length:b.count},(_,i)=>option('chapter',i+1,'Розділ '+(i+1),i+1===b.ch)).join(''))
 menu.children[b.ch-1].scrollIntoView({block:'center'});return
 case 'chapter':if(+v!==b.ch)chapter(+v);break
 case 'prev':chapter(b.ch-1);break
 case 'next':chapter(b.ch+1);break
 case 'back':b.pos=Math.max(0,b.pos-15);progress();break
 case 'forward':b.pos=Math.min(b.len,b.pos+30);progress();break
 case 'play':if(b.pos>=b.len)chapter(b.ch<b.count?b.ch+1:1);playing=!playing;progress();break
 case 'collapse':return back()
 case 'library':case 'search':return visit(id)
 case 'select':return visit('book/'+v)
 }
 dialog.close();controls()
})
dialog.addEventListener('click',e=>{
 const r=dialog.getBoundingClientRect()
 if(e.clientX<r.left||e.clientX>r.right||e.clientY<r.top||e.clientY>r.bottom)dialog.close()
})
seek.oninput=()=>{current.pos=+seek.value;progress()}
setInterval(()=>{
 if(until&&Date.now()>=until){playing=false;until=0;controls();if(route!=='player')draw();notice('Таймер завершився')}
 if(until)$('#timer').textContent=Math.ceil((until-Date.now())/60000)+' хв'
 if(!playing)return
 current.pos+=rate
 if(current.pos>=current.len){
 if(stopAtEnd){playing=false;stopAtEnd=false;current.pos=current.len;controls();if(route!=='player')draw();notice('Розділ завершено')}
 else if(current.ch<current.count)chapter(current.ch+1)
 else{current.pos=current.len;playing=false;controls();if(route!=='player')draw()}
 }
 progress()
},1000)
new ResizeObserver(()=>{if(!$('#full').hidden)plot()}).observe($('.wave'))
