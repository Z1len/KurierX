import {escape as h} from './model.mjs?v=270.2'

const clamp = (x,lo,hi) => Math.min(hi,Math.max(lo,x))
export function mercator({lat,lon}) {
  if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat)>85 || Math.abs(lon)>180) return null
  return {x:(lon+180)/360, y:(1-Math.asinh(Math.tan(lat*Math.PI/180))/Math.PI)/2}
}
export function fit(points,width,height) {
  const x = points.map(p=>p.x), y = points.map(p=>p.y)
  const dx = Math.max(...x)-Math.min(...x), dy = Math.max(...y)-Math.min(...y)
  return {
    x:(Math.max(...x)+Math.min(...x))/2,
    y:(Math.max(...y)+Math.min(...y))/2,
    z:clamp(Math.floor(Math.log2(Math.min(Math.max(100,width-112)/(256*dx), Math.max(100,height-96)/(256*dy)))),3,17)
  }
}
export function streetMap(root,orders,onPick) {
  const points = orders.map(o=>({...o,p:mercator(o)})).filter(o=>o.p)
  if (!points.length) {
    root.outerHTML='<div class="notice">У этого кольца нет сохранённых координат. Заказы доступны списком.</div>'
    return {focus(){},stop(){}}
  }
  root.innerHTML=`<div class="tiles"></div><div class="overlay"></div>
    <div class="controls"><button aria-label="Приблизить" data-zoom="1">+</button>
    <button aria-label="Отдалить" data-zoom="-1">−</button>
    <button aria-label="Показать все точки" data-zoom="0">⊙</button></div>
    <a target="_blank" rel="noopener" href="https://www.openstreetmap.org/copyright">© OpenStreetMap</a>`
  const tiles = root.querySelector('.tiles'), overlay = root.querySelector('.overlay')
  let view, drag, active, stopped=false
  const images = new Map()
  function paint() {
    if (stopped) return
    const width=root.clientWidth, height=root.clientHeight
    if (!view) view=fit(points.map(p=>p.p),width,height)
    const n=2**view.z, scale=256*n, left=view.x*scale-width/2, top=view.y*scale-height/2
    const visible=new Set()
    for (let x=Math.max(0,Math.floor(left/256));x<n && x*256<left+width;x++) {
      for (let y=Math.max(0,Math.floor(top/256));y<n && y*256<top+height;y++) {
        const path=`${view.z}/${x}/${y}`
        visible.add(path)
        let image=images.get(path)
        if (!image) {
          image=new Image()
          image.alt=''
          image.src=`https://tile.openstreetmap.org/${path}.png`
          image.onerror=()=>{if (!stopped) root.parentElement.querySelector('.map-error').hidden=false}
          images.set(path,image)
          tiles.append(image)
        }
        image.style.left=Math.round(x*256-left)+'px'
        image.style.top=Math.round(y*256-top)+'px'
      }
    }
    for (const [k,img] of images) if (!visible.has(k)) {img.remove();images.delete(k)}
    const coords=points.map(o=>({x:o.p.x*scale-left,y:o.p.y*scale-top}))
    const placed=[]
    let lines='',markers=''
    for (const [i,o] of points.entries()) {
      const a=coords[i]
      let {x,y}=a
      for (let j=0;j<40 && placed.some(v=>Math.hypot(v.x-x,v.y-y)<31);j++) {
        const angle=j*Math.PI/4, distance=35+33*Math.floor(j/8)
        x=a.x+distance*Math.cos(angle)
        y=a.y+distance*Math.sin(angle)
      }
      placed.push({x,y})
      if(x!==a.x || y!==a.y) lines+=`<line stroke="white" x1="${a.x}" y1="${a.y}" x2="${x}" y2="${y}"/>`
      markers+=`<button type="button" class="pin ${o.color} ${active===o.n?'active':''}" data-point="${o.n}"
        title="${h(o.address)}" style="left:${x}px;top:${y}px">${o.n}</button>`
    }
    const route=coords.map(p=>p.x+','+p.y).join(' ')
    overlay.innerHTML=`<svg><polyline fill="none" stroke="#15191f" stroke-width="5" stroke-dasharray="7 5" points="${route}"/>
      <polyline fill="none" stroke="#ff753f" stroke-width="3" stroke-dasharray="7 5" points="${route}"/>${lines}</svg>${markers}`
  }
  function focus(num) {
    active=num
    const p=points.find(p=>p.n===num)?.p
    if(p) view={...view,...p}
    paint()
  }
  root.onclick=e=>{
    const point=e.target.closest('[data-point]')?.dataset.point
    const zoom=e.target.closest('[data-zoom]')?.dataset.zoom
    if (point) { focus(+point); onPick(+point) }
    if (zoom) { view=zoom==='0'?null:{...view,z:clamp(view.z+Number(zoom),3,19)};paint() }
  }
  root.onpointerdown=e=>{
    if(e.target.closest('button,a'))return
    drag={ptr:e.pointerId,x:e.clientX,y:e.clientY,start:view}
    root.setPointerCapture(e.pointerId)
  }
  root.onpointermove=e=>{
    if(e.pointerId!==drag?.ptr)return
    const scale=256*2**drag.start.z
    view={...view,x:clamp(drag.start.x+(drag.x-e.clientX)/scale,0,1),y:clamp(drag.start.y+(drag.y-e.clientY)/scale,0,1)}
    paint()
  }
  root.onlostpointercapture=()=>{drag=null}
  const ro=new ResizeObserver(paint)
  ro.observe(root)
  paint()
  return {focus, stop(){stopped=true;ro.disconnect()}}
}
