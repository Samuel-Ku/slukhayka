const extra=[
 ['Тіні забутих предків','Михайло Коцюбинський','Класика','#9cbfff'],
 ['Лісова пісня','Леся Українка','Класика','#97e3c2'],
 ['Війна світів','Герберт Веллс','Фантастика','#e6bbff'],
 ['Острів скарбів','Роберт Стівенсон','Пригоди','#9bd7e8'],
 ['Собор Паризької Богоматері','Віктор Гюго','Класика','#ffac9e'],
 ['Intermezzo','Михайло Коцюбинський','Класика','#ffcf7e']
]
const novels=extra.map(([title,author,genre,color],i)=>({id:'art'+i,title,author,genre,color,src:'atlas.png',tile:i,ch:[4,2,7,1,1,1][i],count:[9,5,27,34,41,3][i],pos:[276,320,158,0,0,0][i],len:[1220,964,1030,900,1650,880][i],marks:[]}))
books.forEach((b,i)=>b.genre=['Фантастика','Фентезі','Фентезі','Фентезі','Детектив','Пригоди','Пригоди'][i])
books.push(...novels)
const catalog=[books[0],...novels,...books.slice(1,7)]
const voices=['Андрій Мельник','Олена Кравець','Марко Левченко']
const voice=b=>b.voice||voices[catalog.indexOf(b)%3]
const byId=id=>catalog.find(b=>b.id===id)||current
const navs={listen:['Слухати','listen'],explore:['Огляд','explore'],library:['Мої книги','library'],friends:['Друзі','friends']}
const saved=new Set(catalog.slice(0,5).map(b=>b.id)), liked=new Set(['art0','dune']),offline=new Set(['art1','art0'])
const collections={'Коротко перед сном':[6,2,1],'Між світами':[0,3,7,9],'Морські пригоди':[4,11],'Українська класика':[1,2,6]}
const series={'Епоха божевілля':[7,9],'Хроніки Дюни':[0]}
const genres=[...new Set(catalog.map(b=>b.genre))]
const prefs={language:'Українська',content:'Українська',storage:'Пам’ять пристрою',wifi:true,private:false,recommend:true,glass:true,compact:false}
const labels={language:'Мова застосунку',content:'Мови книжок',storage:'Місце збереження',network:'Мережа й приватність',sources:'Джерела аудіо',recommend:'Рекомендації',downloads:'Завантаження',achievements:'Досягнення',rating:'Мої оцінки',settings:'Налаштування',profile:'Профіль',search:'Пошук',series:'Серії',collections:'Колекції',people:'Автори',voices:'Виконавці',top:'Топ 100',genres:'Жанри',web:'Перегляд джерела',stats:'Статистика'}
const escapeHtml=s=>String(s).replaceAll('&','&amp;').replaceAll('"','&quot;').replaceAll('<','&lt;').replaceAll('>','&gt;')
const act=(a,v,html,cls='',label='')=>`<button class="${cls}" data-action="${a}" data-id="${escapeHtml(v)}" ${label?'aria-label="'+escapeHtml(label)+'"':''}>${html}</button>`
const link=(v,html,cls='',label='')=>act('go',v,html,cls,label)
const jump=(v,name,ico,sub='')=>link(v,`${ico?icon(ico):''}<span>${name}${sub?'<small>'+sub+'</small>':''}</span>${icon('right',18)}`,'entry')
const section=(title,path='')=>`<div class="section"><h2>${title}</h2>${path?link(path,'Усі '+icon('right',16)):''}</div>`
const empty=title=>`<div class="empty">${icon('library',35)}<h3>${title}</h3>${link('explore','Перейти до огляду','pill')}</div>`
const rail=(list,grid=false)=>list.length?`<div class="${grid?'grid':'rail'}">${list.map(b=>link('book/'+b.id,cover(b)+'<b>'+b.title+'</b><small>'+b.author+'</small>','poster',b.title+', '+b.author)).join('')}</div>`:empty('Тут поки немає книжок')
const lineBook=(b,tag='')=>link('book/'+b.id,`${cover(b)}<span><b>${b.title}</b><small>${b.author}</small></span><em>${tag||percent(b)+'%'}</em>${icon('right',16)}`,'entry bookrow',b.title+', '+b.author)
const listBooks=list=>list.length?list.map(b=>lineBook(b)).join(''):empty('Книжок не знайдено')
const facets=(items,selected,action)=>'<div class="chips">'+items.map(n=>act(action,n,n,n===selected?'chip active':'chip')).join('')+'</div>'
const meter=b=>`<div class="meter"><i style="width:${percent(b)}%"></i></div>`
const details=b=>`<div class="metadata">${b.genre} · ${b.count} розд. · ${Math.floor(b.count*b.len/3600)} год ${Math.floor(b.count*b.len/60)%60} хв</div>`
const intro=[
 'На пустельній планеті Арракіс юний Пол Атрід опиняється в центрі боротьби за найціннішу речовину у Всесвіті. Серед пісків на нього чекає народ, який давно знає його ім’я.',
 'Поміж карпатських полонин Іван і Марічка ростуть у родинах, які ворогують поколіннями. У їхній історії людські голоси переплітаються з голосами гір.',
 'Навесні в поліському лісі звучить сопілка Лукаша. Її чує Мавка, і світ людей раптом стає зовсім близьким.',
 'Після спалаху на Марсі неподалік Лондона падає дивний циліндр. Світ, який здавався безпечним, змінюється за одну ніч.',
 'У скрині старого моряка Джим знаходить карту острова. На пошуки скарбів він вирушає разом із командою «Еспаньйоли».',
 'Париж XV століття. Під склепіннями собору переплітаються долі Есмеральди, Квазімодо й Клода Фролло.',
 'Утомлений людськими голосами оповідач їде за місто. Серед нив і співу жайворонків він знову вчиться слухати.'
]
let tab='Усі',social='Стрічка',category='Усі',query='',route='',arg='',prior='listen',stack=[],request=true
const friends=['Марія Коваль','Остап Левчук','Софія Гай']
const app=$('#screens'),full=$('#full')
const playBtn=(b,text)=>act('start',b.id,icon('play',23)+text,'primary')
function home(){
 const b=current
 return `<div class="hero"><div class="hero-copy"><div class="kicker">${icon('sound',20)} Зараз слухаю</div><h1>${b.title}</h1><p>${b.author}</p>
 <div class="readout"><span>Розділ ${b.ch} з ${b.count}</span><span>${percent(b)}%</span></div>${meter(b)}
 <div class="actions">${playBtn(b,playing?'До плеєра':'Продовжити')}${link('book/'+b.id,icon('more'),'round glass','Про книжку')}</div></div>
 ${link('book/'+b.id,cover(b),'hero-art',b.title)}</div>
 ${section('На черзі','explore')}${rail(catalog.filter(x=>x!==b).slice(0,6))}
 ${section(prefs.recommend?'Добірки для тебе':'Колекції','collections')}${tiles(collections)}
 ${section('Твій тиждень','stats')}${stats()}`
}
function tiles(data){return '<div class="tiles">'+Object.entries(data).map(([name,ids])=>link('collection/'+name,`<img alt="" src="atlas.png" class="tileimg t${ids[0]%6}"><b>${name}</b>${icon('arrow')}`,'tile')).join('')+'</div>'}
function explore(){
 const filtered=catalog.filter(b=>category==='Усі'||b.genre===category)
 return `<h1>Огляд</h1>${link('search',icon('search')+'Книжка, автор або виконавець','searchbox glass')}${facets(['Усі',...genres],category,'genre')}
 ${category==='Усі'?section('Вибір редакції','top')+rail([...novels,books[0]])+
 '<div class="directory">'+[['genres','library'],['series','chapters'],['collections','explore'],['top','star'],['people','friends'],['voices','sound']].map(([key,i])=>jump(key,labels[key],i)).join('')+'</div>'+section('Світи фантастики','genre/Фантастика')+rail(catalog.filter(b=>b.genre==='Фантастика')):rail(filtered,true)}`
}
function library(){
 const filtered=catalog.filter(b=>({'Усі':saved.has(b.id),'Завантажені':offline.has(b.id),'Обрані':liked.has(b.id),'Слухаю':saved.has(b.id)&&percent(b)>0})[tab])
 return `<div class="line"><h1>Мої книги</h1>${link('search',icon('search'),'round glass','Пошук')}</div>${facets(['Усі','Слухаю','Завантажені','Обрані'],tab,'libraryTab')}
 ${listBooks(filtered)}${section('У медіатеці')}${jump('downloads','Завантаження','download')}${jump('rating','Мої оцінки','star')}${jump('stats','Статистика','sound')}`
}
function detail(b){
 const i=catalog.indexOf(b)
 const cycle=Object.keys(series).find(k=>series[k].includes(i))
 return `<div class="detail"><div class="feature">${cover(b)}</div><div><h1>${b.title}</h1>
 ${link('person/'+b.author,b.author+icon('right',17),'author')}${details(b)}
 <div class="actions">${playBtn(b,b.pos?'Продовжити':'Слухати')}${act('like',b.id,icon('star'),'round glass '+(liked.has(b.id)?'lit':''),liked.has(b.id)?'Прибрати з обраного':'В обране')}${act('download',b.id,icon(offline.has(b.id)?'check':'download'),'round glass',offline.has(b.id)?'Прибрати завантаження':'Завантажити')}</div>
 ${act('save',b.id,icon(saved.has(b.id)?'check':'library',19)+(saved.has(b.id)?'У моїх книгах':'До моїх книг'),'save')}${intro[i]?'<p class="synopsis">'+intro[i]+'</p>':''}
 ${act('voice',b.id,icon('sound')+'<span>Начитка<small>'+voice(b)+'</small></span>'+icon('down',18),'entry')}
 ${link('contents/'+b.id,icon('chapters')+'<span>Розділи</span>'+b.count+icon('right',18),'entry')}
 ${cycle?jump('cycle/'+cycle,cycle,'library'):''}${jump('web/'+b.id,'Джерело аудіо','explore')}${stars(b)}</div></div>
 ${section('Слухати далі')}${rail(catalog.filter(x=>x!==b).slice(0,6))}`
}
function stars(b){return '<div class="stars">'+[1,2,3,4,5].map(n=>act('rateBook',b.id+':'+n,icon('star'),n<=b.rating?'lit':'','Оцінка '+n+' із 5')).join('')+'</div>'}
function stats(){return '<div class="chart"><div><strong>4 год 38 хв</strong><small>За останні 7 днів</small></div>'+[42,70,25,44,85,58,32].map((n,i)=>'<div><i style="height:'+n+'px"></i>'+['Пн','Вт','Ср','Чт','Пт','Сб','Нд'][i]+'</div>').join('')+'</div>'}
const person=(name,i)=>link('friend/'+i,'<span class="avatar a'+i+'">'+name[0]+'</span><span>'+name+'<small>Слухає · '+novels[i].title+'</small></span>'+icon('right',16),'entry')
function community(){
 return '<h1>Друзі</h1>'+facets(['Стрічка','Друзі','Запити'],social,'social')+
 (social==='Друзі'?friends.map(person).join(''):social==='Запити'?request?'<div class="request"><h2>Ірина Лісова</h2><p>Хоче додати тебе в друзі</p><div class="actions">'+act('accept','','Прийняти','primary')+act('decline','','Відхилити','pill')+'</div></div>':empty('Запитів немає'):
 '<div class="feed">'+friends.map((name,i)=>'<article>'+person(name,i)+lineBook(novels[i],['Сьогодні','Вчора','У неділю','Щойно'][i])+'</article>').join('')+'</div>')
}
const toggle=(key,name)=>act('switch',key,'<span>'+name+'</span><i class="switch '+(prefs[key]?'on':'')+'"></i>','entry',name+(prefs[key]?', увімкнено':', вимкнено'))
const indexList=(items,type)=>items.map(n=>jump(type+'/'+n,n)).join('')
const pickers={language:['Українська','Polski','English'],content:['Українська','Англійська','Польська','Усі мови'],storage:['Пам’ять пристрою','Картка пам’яті']}
function results(){return listBooks(catalog.filter(b=>[b.title,b.author,voice(b)].join(' ').toLowerCase().includes(query.trim().toLowerCase())))}
function page(){
 if(route==='listen')return home()
 if(route==='explore')return explore()
 if(route==='library')return library()
 if(route==='friends')return community()
 if(route==='book')return detail(byId(arg))
 const b=byId(arg),title=labels[route]||({contents:'Розділи',friend:friends[arg]})[route]||arg
 const h='<h1>'+escapeHtml(title)+'</h1>'
 if(pickers[route])return h+pickers[route].map(n=>act('choice',n,'<span>'+n+'</span>'+(prefs[route]===n?icon('check'):''),'entry')).join('')
 switch(route){
 case 'search':return h+'<label class="searchbox glass">'+icon('search')+'<input type="search" placeholder="Книжка, автор або виконавець" aria-label="Пошук" value="'+escapeHtml(query)+'"></label><div id="results">'+results()+'</div>'
 case 'contents':return h+'<p>'+b.title+'</p>'+Array.from({length:b.count},(_,i)=>act('part',i+1,icon(i+1===b.ch?'sound':'play',19)+'<span>Розділ '+(i+1)+'</span>'+time(b.len),'entry')).join('')
 case 'profile':return '<div class="identity"><span class="avatar">О</span><h1>Олександр</h1><p>Читаю вухами з 2024 року</p></div>'+stats()+jump('achievements','Досягнення','star')+jump('rating','Мої оцінки','bookmark')+jump('friends','Друзі','friends')+jump('settings','Налаштування','settings')
 case 'stats':return h+stats()+section('За рік')+jump('achievements','126 годин · 12 книжок','star')+section('Найчастіше слухаю')+listBooks(catalog.slice(0,3))
 case 'achievements':return h+'<div class="medal">'+icon('star',64)+'</div><h2>Сім днів поспіль</h2><p>Ти слухав книжки щодня цього тижня.</p>'+stats()+section('Наступна відзнака')+'<p>Книжкова полиця · 12 із 15 книжок</p><div class="meter"><i style="width:80%"></i></div>'
 case 'rating':return h+catalog.filter(b=>saved.has(b.id)||b.rating).map(b=>lineBook(b)+stars(b)).join('')
 case 'downloads':return h+jump('storage','Зберігати в','download',prefs.storage)+toggle('wifi','Завантажувати лише через Wi-Fi')+section('На пристрої')+listBooks(catalog.filter(b=>offline.has(b.id)))
 case 'settings':return h+jump('profile','Олександр','friends','Мій профіль')+section('Вигляд')+toggle('glass','Прозорі панелі')+toggle('compact','Компактні списки')+jump('language',labels.language,'settings',prefs.language)+section('Бібліотека')+['content','recommend','downloads','sources','network'].map((n,i)=>jump(n,labels[n],['library','star','download','sound','settings'][i])).join('')
 case 'network':return h+toggle('wifi','Завантажувати лише через Wi-Fi')+toggle('private','Приховати активність від друзів')+jump('sources',labels.sources,'sound')
 case 'recommend':return h+toggle('recommend','Враховувати історію слухання')+section('Улюблені жанри')+genres.map(n=>toggle(n,n)).join('')
 case 'sources':return h+'<p>Обери, звідки відтворювати книжки.</p>'+['4read','Слухай','Спільна бібліотека'].map(n=>toggle(n,n)).join('')
 case 'web':return h+'<div class="searchbox">'+icon('explore')+'4read.org</div>'+lineBook(b)+details(b)+jump('sources',labels.sources,'settings')+link('book/'+b.id,'До книжки','pill')
 case 'friend':return h+section('Зараз слухає')+lineBook(novels[arg])+section('Улюблені книжки')+rail(novels.slice().reverse())
 case 'genres':return h+indexList(genres,'genre')
 case 'people':return h+indexList([...new Set(catalog.map(b=>b.author))],'person')
 case 'voices':return h+indexList(voices,'person')
 case 'person':return h+rail(catalog.filter(b=>b.author===arg||voice(b)===arg),true)
 case 'genre':return h+rail(catalog.filter(b=>b.genre===arg),true)
 case 'series':return h+indexList(Object.keys(series),'cycle')
 case 'collections':return h+tiles(collections)
 case 'collection':case 'cycle':return h+rail(((route==='cycle'?series:collections)[arg]||[]).map(i=>catalog[i]),true)
 case 'top':return h+catalog.map((b,i)=>lineBook(b,'№ '+(i+1))).join('')
 default:return home()
 }
}
function mini(){
 return '<div class="mini glass">'+act('go','player',cover(current)+'<span><b>'+current.title+'</b><small>Розділ '+current.ch+' · '+time(current.pos)+'</small></span>','mini-info','До плеєра · '+current.title)+act('rew','',''+icon('rewind',23),'','Назад на 15 секунд')+act('pause','',icon(playing?'pause':'play',24),'disc',playing?'Пауза':'Слухати')+meter(current)+'</div>'
}
function draw(){
 const player=route==='player',base=!!navs[route]
 app.hidden=player;full.hidden=!player
 document.body.classList.toggle('browse',!player)
 document.body.classList.toggle('opaque',!prefs.glass)
 document.body.classList.toggle('dense',prefs.compact)
 if(player){app.innerHTML='';render();return}
 const theme=route==='book'?byId(arg):route==='explore'?novels[0]:current
 document.documentElement.style.setProperty('--accent',theme.color)
 $('.light img').src=theme.src
 $('.light img').className=theme.tile===undefined?'':'t'+theme.tile
 const nav='<nav class="tabs glass">'+Object.entries(navs).map(([k,[name,g]])=>link(k,icon(g)+name,k===(base?route:prior)?'selected':'')).join('')+'</nav>'
 app.innerHTML='<header>'+(base?link('listen',$('#full .brand').innerHTML,'brand'):act('return','',icon('back'),'round glass','Назад'))+nav+'<div class="headtools">'+link('settings',icon('settings'),'round','Налаштування')+link('profile','О','avatar','Профіль')+'</div></header><div class="view '+(base||['book','collection','cycle','genre','person','collections'].includes(route)?'':'narrow')+'">'+page()+'</div><aside>'+(route==='listen'?'':mini())+'</aside>'
 if(route==='search')$('#results').previousElementSibling.querySelector('input').focus({preventScroll:true})
}
function visit(path,push=true,y=0){
 if(!/^[a-z]+(\/[\p{L}0-9 .’ʼ-]+)?$/u.test(path))path='listen'
 clearTimeout(toastId);$('#toast').textContent=''
 if(dialog.open)dialog.close()
 if(push){stack.length=history.state?.depth||0;stack.push({path:route+(arg?'/'+arg:''),y:scrollY,prior});history.pushState({depth:stack.length},'','#'+encodeURI(path))}
 ;[route,arg='']=path.split('/')
 if(navs[route])prior=route
 draw();window.scrollTo(0,y)
}
function back(){if(history.state?.depth)history.back();else{history.replaceState({depth:0},'','#'+prior);visit(prior,false)}}
window.addEventListener('popstate',e=>{
 const item=stack[e.state?.depth||0]
 if(item)prior=item.prior
 visit(decodeURI(location.hash.slice(1))||'listen',false,item?.y||0)
})
function start(b,ch){
 if(current!==b)stopAtEnd=false
 current=b;saved.add(b.id);playing=true
 if(ch){b.ch=ch;b.pos=0}
 visit('player')
}
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!dialog.open&&route!=='listen')back()})
document.addEventListener('input',e=>{
 if(e.target.matches('#screens input[type=search]')){query=e.target.value;$('#results').innerHTML=results()}
})
document.addEventListener('click',e=>{
 const el=e.target.closest('[data-action]')
 if(!el)return
 const {action:a,id:v}=el.dataset
 switch(a){
 case 'go':return visit(v)
 case 'return':return back()
 case 'start':return start(byId(v))
 case 'part':return start(byId(arg),+v)
 case 'rew':current.pos=Math.max(0,current.pos-15);progress();break
 case 'pause':if(current.pos>=current.len)chapter(current.ch<current.count?current.ch+1:1);playing=!playing;controls();break
 case 'genre':category=v;break
 case 'libraryTab':tab=v;break
 case 'social':social=v;break
 case 'choice':prefs[route]=v;break
 case 'switch':prefs[v]=!prefs[v];break
 case 'accept':friends.push('Ірина Лісова');request=false;social='Друзі';break
 case 'decline':request=false;break
 case 'rateBook':{const [key,n]=v.split(':');byId(key).rating=+n;break}
 case 'voice':return panel('Начитка',voices.map(name=>act('narrator',name,name+(name===voice(byId(arg))?icon('check'):''))).join(''))
 case 'narrator':byId(arg).voice=v;dialog.close();break
 case 'like':case 'save':case 'download':{
 const set={like:liked,save:saved,download:offline}[a]
 if(set.has(v))set.delete(v);else{set.add(v);saved.add(v)}
 notice(({like:['Прибрано з обраного','Додано в обране'],save:['Прибрано з моїх книг','Додано в мої книги'],download:['Завантаження прибрано','Доступно офлайн']})[a][+set.has(v)])
 break}
 }
 draw()
 const after=all('#screens [data-action]').find(n=>n.dataset.action===a&&n.dataset.id===v)
 after?.focus({preventScroll:true})
})
function refreshMini(){
 const caption=$('.mini-info span>small')
 if(route==='listen'){
 const live=$('.hero-copy')
 if(live){live.querySelector('.readout span').textContent='Розділ '+current.ch+' з '+current.count;live.querySelector('.readout span:last-child').textContent=percent(current)+'%';live.querySelector('.meter i').style.width=percent(current)+'%'}
 }
 if(caption){caption.textContent='Розділ '+current.ch+' · '+time(current.pos);$('.mini .meter i').style.width=percent(current)+'%'}
}
for(const name of ['4read','Слухай','Спільна бібліотека','Фантастика'])prefs[name]=true
history.scrollRestoration='manual'
const first=decodeURI(location.hash.slice(1))||'listen'
window.addEventListener('hashchange',()=>{
 const path=decodeURI(location.hash.slice(1))||'listen'
 if(path!==(route+(arg?'/'+arg:'')))visit(path,false)
})
history.replaceState({depth:0},'','#'+encodeURI(first))
visit(first,false)
