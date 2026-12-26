const fs=require('fs')
const read=p=>fs.readFileSync(p,'utf8')
const uri=(p,m)=>'data:'+m+';base64,'+fs.readFileSync(p).toString('base64')
const dir='../../2026-ui-refresh/assets/'
const fonts=read(dir+'fonts/fonts.css').replace(/url\('([^']+)'\)/g,(_,p)=>"url('"+uri(dir+'fonts/'+p,'font/woff2')+"')")
const images={'dune.png':uri('dune.png','image/png'),'atlas.png':uri('atlas.png','image/png')}
for(const id of ['trochy','vidma','problema','shchur','ispyt','vkrady'])images[dir+'covers/'+id+'.webp']=uri(dir+'covers/'+id+'.webp','image/webp')
const code=[read('../icons.js'),read('horizon.js').replace("src:id==='dune'?'dune.png':'../../2026-ui-refresh/assets/covers/'+id+'.webp'","src:assets[id==='dune'?'dune.png':'../../2026-ui-refresh/assets/covers/'+id+'.webp']"),read('screens.js').replace("src:'atlas.png'","src:assets['atlas.png']").replace('src="atlas.png"','src="${assets[\'atlas.png\']}"')].join('\n;\n')
const html=read('index.html').replace(/<link rel="stylesheet"[\s\S]*?<\/head>/,()=>'<style>'+fonts+read('horizon.css')+read('screens.css')+'</style></head>').replace('src="dune.png"','').replace('</body>',()=>'<script>const assets='+JSON.stringify(images)+';\nfor(const [path,url] of Object.entries(assets)){const buf=Uint8Array.from(atob(url.split(",")[1]),c=>c.charCodeAt(0));assets[path]=URL.createObjectURL(new Blob([buf],{type:url.slice(5,url.indexOf(";"))}))}\n'+code+'</script></body>')
fs.writeFileSync('Слухайка — Обрій.html',html)
