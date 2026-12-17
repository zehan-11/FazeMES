// Render the fixed handbook with the project's existing Markdown parser. The output runs offline.
const fs = require('node:fs')
const path = require('node:path')
const { createRequire } = require('node:module')
const frontend = createRequire(path.resolve(__dirname, '../../../frontend/package.json'))
const md = frontend('markdown-it')({ html: false, linkify: false })
const chapters = JSON.parse(fs.readFileSync(0, 'utf8'))
const escape = md.utils.escapeHtml
md.renderer.rules.table_open = () => '<div class="scroll"><table>'
md.renderer.rules.table_close = () => '</table></div>'
const nav = chapters.map(c =>
  `<a href="#${c.id}"><span>${c.id.slice(1)}</span>${escape(c.title)}</a>`
).join('')
const body = chapters.map((c, i) => {
  let caption = i === 0 ? '总览' : (i < 4 ? '运行与接入' : (i < 9 ? '实测与证据' : '交接与演示'))
  return `<section id="${c.id}" aria-labelledby="t${i}">
    <header><small>${caption}　/　${c.id.slice(1)} · 11</small>
      <h1 id="t${i}">${escape(c.title)}</h1></header>
    ${md.render(c.body)}
    <footer><span>FazeMES　/　成员 D　·　${c.id.slice(1)}</span>
      <a href="#${chapters[(i+1)%chapters.length].id}">${i===10 ? '回到首页' : escape(chapters[i+1].title)}　→</a>
    </footer></section>`
}).join('')

process.stdout.write(`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer"><title>FazeMES · 智能运维与系统性能管理</title>
<style>
*{box-sizing:border-box}
:root{--ink:#102b48;--blue:#145699;--muted:#506883;--edge:#d8e3ee;--sea:#087267}
body{margin:0;background:#f2f6fa;color:var(--ink);font:16px/1.85 "Segoe UI","Microsoft YaHei",sans-serif}
a{color:var(--blue);text-underline-offset:4px;text-decoration-thickness:1px}
a:hover{text-decoration:underline}
aside{width:255px;position:fixed;inset:0 auto 0 0;padding:30px 17px 15px;color:#fff;background:#102c49;overflow:auto;z-index:3}
.brand{padding:0 12px 22px;line-height:1.65;border-bottom:1px solid #34516c;font-weight:650;font-size:22px;letter-spacing:.5px}
.brand b{font-size:14px;margin:0 0 0 8px;display:inline-block;color:#9cf1dd;border:1px solid #4f8a88;padding:0 7px;border-radius:6px;vertical-align:3px}
.brand small{font-weight:400;display:block;color:#c3d6e9;font-size:13px}
nav{margin:18px 0}
nav a{display:flex;gap:14px;align-items:center;font-size:14px;border-radius:7px;color:#d8e8fa;text-decoration:none;padding:9px 12px;margin-bottom:2px}
nav a span{font-size:12px;color:#96b6d4;font-variant-numeric:tabular-nums}
nav a[aria-current],nav a:hover{color:#fff;background:#255176;text-decoration:none}
nav a[aria-current] span{color:#8bf2dd}
.info{font-size:13px;color:#a8c3db;margin:20px 12px}
main{margin-left:255px;padding:22px clamp(20px,4vw,76px) 90px}
.wrap{max-width:1110px;margin:auto}
.bar,.actions,.quick,footer{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.bar,footer{justify-content:space-between}
.bar{margin:0 0 18px;color:var(--muted);font-size:14px}
button,.quick a,.actions a{font:inherit;cursor:pointer;border-radius:6px;border:1px solid #ceddea;background:white;color:var(--blue);padding:4px 13px;text-decoration:none}
button:hover,.actions a:hover,.quick a:hover{background:#e3f0fe}
#toggle{display:none}
.cover{background:#153f67;color:#fff;border-radius:14px;padding:32px 36px 26px;margin-bottom:22px}
.cover small{color:#99e3d9;font-size:14px;letter-spacing:2px}
.cover h1{font-size:clamp(25px,3vw,39px);margin:6px 0 22px;color:#fff;letter-spacing:1px}
.metrics{display:grid;grid-template-columns:repeat(3,1fr);border-top:1px solid #426584;padding-top:15px;margin-bottom:22px;gap:10px}
.metrics span{font-size:14px;color:#d5e5f6}
.metrics b{font-size:25px;display:block;color:white;line-height:1.5;font-variant-numeric:tabular-nums}
.quick a{color:#e6f3ff;background:#224c73;border-color:#6b90b0;font-size:14px;padding:6px 16px}
.quick a:first-child{background:#95efdc;border-color:#95efdc;color:#093749;font-weight:650}
.quick a:hover{background:#fff;color:var(--ink)}
section{scroll-margin-top:16px;background:white;padding:30px 36px 22px;border:1px solid var(--edge);border-radius:12px;margin-bottom:22px;overflow-wrap:anywhere}
header small{font-size:13px;font-weight:600;color:var(--sea);letter-spacing:.8px}
h1,h2,h3{line-height:1.45}
h1{font-size:27px;margin:4px 0 18px}
h2{font-size:20px;margin:30px 0 10px;border-left:4px solid #27a996;padding-left:12px}
h3{font-size:17px;margin-top:23px}
p,ul,ol{margin:12px 0}
ul,ol{padding-left:1.5em}
li{padding-left:3px;margin:8px 0}
li::marker{color:var(--sea);font-weight:650}
img{display:block;margin:15px auto;width:100%;max-width:100%;height:auto;border:1px solid var(--edge);border-radius:8px}
.scroll{max-width:100%;overflow:auto;margin:16px 0;border:1px solid var(--edge);border-radius:8px}
table{width:100%;min-width:560px;font-size:14px;border-collapse:collapse;line-height:1.7;font-variant-numeric:tabular-nums}
th{background:#eaf2fa;text-align:left;color:#183f60}
th,td{vertical-align:top;padding:10px 13px;min-width:92px}
td{border-top:1px solid #e6edf3}
tr:nth-child(even){background:#f7fafd}
#s06 table{min-width:715px}
#s04 td:first-child{font-family:Consolas,monospace;font-weight:bold;color:var(--sea);min-width:65px}
#s04 td:nth-child(2){min-width:142px}
code{font-family:Consolas,"Microsoft YaHei",monospace;font-size:.94em;background:#eff4f9;color:#154b7d;padding:1px 4px;border-radius:4px}
pre{margin:15px 0;padding:15px;border-radius:8px;background:#112e48;position:relative}
pre code{color:#d8f6fc;display:block;padding-right:62px;white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.8;background:none;font-size:14px}
.copy{position:absolute;right:10px;top:10px;font-size:12px;padding:3px 8px}
footer{border-top:1px solid var(--edge);margin-top:26px;padding-top:15px;font-size:13px;color:var(--muted)}
footer a{text-decoration:none}
@media(max-width:930px){
 aside{display:none;max-width:95vw;box-shadow:10px 0 40px #0004}
 aside.open{display:block}
 main{margin-left:0;padding:0 12px 40px}
 #toggle{display:inline-block}
 .bar{position:sticky;top:0;z-index:2;background:#f2f6fa;padding:10px 0;margin:0;gap:5px}
 .bar>span{display:none}
 .actions{gap:6px}
 section{scroll-margin-top:65px}
 section,.cover{padding:22px 17px}
 body{font-size:15px}
 .metrics b{font-size:18px}
 .metrics span{font-size:12px}
 .quick{gap:7px}
 .quick a{padding:5px 9px}
 button,.actions a{padding:4px 8px}
}
@media screen and (max-width:720px){
 .scroll.stacked{border:0;overflow:visible}
 .stacked table,#s06 .stacked table,.stacked tbody,.stacked tr{display:block;min-width:0}
 .stacked thead{position:absolute;clip-path:inset(100%);width:1px;height:1px;overflow:hidden}
 .stacked tr{border:1px solid var(--edge);border-radius:8px;margin-bottom:14px;background:white}
 .stacked td,.stacked td[style],#s04 .stacked td:nth-child(2){
   display:block!important;padding:7px 12px;min-width:0;text-align:left!important;border:0
 }
 .stacked td:first-child{background:#eaf2fa;font-weight:650;color:var(--blue);border-radius:8px 8px 0 0}
 .stacked td:first-child::before{content:attr(data-field);font-size:12px;font-weight:400;margin-right:10px}
 .stacked td:not(:first-child)::before{content:attr(data-field);display:block;color:var(--sea);font-size:12px;font-weight:600}
}
@media print{
 @page{size:A4;margin:14mm}
 aside,.bar,.quick,button,footer{display:none}
 main{margin:0;padding:0}
 body,section,.cover{background:white;font-size:10pt;padding:0;margin:0;border:none;color:#111}
 .cover *,.metrics b,.metrics span,.cover h1,pre code{color:#102b48}
 pre{background:#f0f4f8}
 pre code{padding:0}
 section+section{break-before:page}
 h1,h2,h3,header{break-after:avoid}
 img,tr,pre{break-inside:avoid}
 .scroll{overflow:visible}
 table,#s06 table{min-width:0;font-size:9pt}
 td,th,#s04 td:nth-child(2){min-width:0;padding:5px}
}
</style></head>
<body>
<aside><div class="brand">FazeMES<b>D</b><small>智能运维与系统性能管理</small></div>
<nav aria-label="交付目录">${nav}</nav>
<div class="info">独立环境验收记录<br>2026 年 12 月 17 日</div></aside>
<main><div class="wrap">
<div class="bar"><button id="toggle" aria-expanded="false">目录</button><span>成员 D　/　课程项目交付</span>
<div class="actions"><a href="http://127.0.0.1:5186/infra/ops" target="_blank" rel="noreferrer">打开本机运维中心 ↗</a>
<button id="print">打印</button></div></div>
<div class="cover"><small>FazeMES　·　独立环境实测</small><h1>智能运维与系统性能管理</h1>
<div class="metrics"><span><b>207 → 16</b>大屏每请求 SQL 次数</span>
<span><b>9 → 1</b>异常观测合并为一条告警</span>
<span><b>3 / 3</b>Redis 连续恢复观测</span></div>
<div class="quick"><a href="#s11">答辩操作步骤</a><a href="#s07">故障回放</a><a href="#s06">性能对照</a><a href="#s08">报告样例</a></div></div>
${body}
</div></main>
<script>
const aside = document.querySelector('aside')
const toggle = document.querySelector('#toggle')
const showMenu = show => {
  aside.classList.toggle('open',show)
  toggle.setAttribute('aria-expanded',String(show))
}
toggle.onclick = () => showMenu(!aside.classList.contains('open'))
document.addEventListener('click',e=>{
  if (e.target.closest('a') || (!aside.contains(e.target) && !toggle.contains(e.target))) showMenu(false)
})
document.addEventListener('keydown',e=>{if(e.key==='Escape') showMenu(false)})
document.querySelector('#print').onclick = () => window.print()
const items = [...document.querySelectorAll('nav a')]
const sections = [...document.querySelectorAll('section')]
document.querySelectorAll('.scroll table').forEach(table=>{
  const fields = [...table.querySelectorAll('th')].map(h=>h.textContent)
  table.querySelectorAll('tbody tr').forEach(row=>{
    Array.from(row.cells).forEach((cell,i)=>cell.dataset.field=fields[i])
  })
  table.parentElement.classList.add('stacked')
})
function current(){
  const visible=sections.filter(s=>s.getBoundingClientRect().top<120).pop()||sections[0]
  items.forEach(a=>{
    if (a.hash==='#'+visible.id) a.setAttribute('aria-current','location')
    else a.removeAttribute('aria-current')
  })
}
window.addEventListener('scroll',current,{passive:true})
current()
document.querySelectorAll('pre').forEach(pre=>{
  const button = document.createElement('button')
  button.className='copy'
  button.textContent='复制'
  button.onclick=async ()=>{
    const code=pre.querySelector('code')
    try{
      await navigator.clipboard.writeText(code.textContent.trimEnd())
      button.textContent='已复制'
    }catch{
      const range=document.createRange()
      range.selectNodeContents(code)
      getSelection().removeAllRanges()
      getSelection().addRange(range)
      button.textContent='已选中'
    }
    setTimeout(()=>button.textContent='复制',2000)
  }
  pre.append(button)
})
</script></body></html>`)
