import {useEffect,useState,type ReactNode} from 'react'
export type Item={key:string;name:string;size:number;category:string;direction:string;peer:string;state:string;time:number;detail?:string;action?:ReactNode;complete:boolean}
export function size(n:number){
 return n<1024?n+' B':n<1048576?(n/1024).toFixed(1)+' KB':n<1073741824?(n/1048576).toFixed(1)+' MB':(n/1073741824).toFixed(2)+' GB'
}
export function when(t:number){return t?new Date(t).toLocaleString('zh-CN',{hour12:false}):'—'}
function type(name:string){
 const e=name.toLowerCase().split('.').pop()||''
 return Object.entries(groups).find(([,v])=>v.includes(e))?.[0]||'其他'
}
const groups:Record<string,string[]>={'图片':'png jpeg jpg gif bmp heic webp svg avif'.split(' '),'视频':'mp4 mkv avi mov webm'.split(' '),'音频':'mp3 wav m4a aac flac'.split(' '),'文档':'doc docx xls xlsx ppt pptx txt csv md'.split(' '),'PDF':['pdf'],'压缩包':'zip 7z tar gz rar'.split(' '),'安装包':'exe msi apk'.split(' ')}
function iso(ms:number){const d=new Date(ms);return new Date(ms-d.getTimezoneOffset()*60000).toISOString().slice(0,10)}
function choice(label:string,value:string,values:string[],choose:(v:string)=>void){
 return <label>{label}<select value={value} onChange={e=>choose(e.currentTarget.value)}>{values.map(v=><option key={v}>{v}</option>)}</select></label>
}
export function TransferView({records,remove,ledger}:{records:Item[];remove:(keys:string[])=>void;ledger:ReactNode}){
 const [category,cat]=useState('全部'),[direction,dir]=useState('全部记录'),[q,query]=useState(''),[filters,open]=useState(false)
 const [kind,setKind]=useState('全部'),[status,state]=useState('全部'),[date,dateFilter]=useState('全部'),[sort,order]=useState('时间'),[desc,descending]=useState(true)
 const [start,from]=useState(''),[end,to]=useState(''),[view,setView]=useState(localStorage.getItem('r5-view')||'列表')
 const [manage,edit]=useState(false),[selected,select]=useState<string[]>([]),[page,goto]=useState(1),[limit,perPage]=useState(20)
 useEffect(()=>{goto(1);select([])},[q,kind,status,date,start,end,sort,desc,category,direction,limit])
 const today=new Date();today.setHours(0,0,0,0)
 const week=new Date(today);week.setDate(week.getDate()-6)
 const filtered=records.filter(r=>(category==='全部'||r.category===category)&&(direction==='全部记录'||direction.startsWith(r.direction))&&r.name.toLowerCase().includes(q.trim().toLowerCase())&&(kind==='全部'||type(r.name)===kind)&&(status==='全部'||status===r.state)&&(date==='全部'||(date==='今天'&&r.time>=+today)||(date==='最近7天'&&r.time>=+week)||(date==='自定义'&&(!start||iso(r.time)>=start)&&(!end||iso(r.time)<=end)))).sort((a,b)=>(sort==='大小'?a.size-b.size:sort==='文件名'?a.name.localeCompare(b.name):a.time-b.time)*(desc?-1:1))
 const pages=Math.max(1,Math.ceil(filtered.length/limit)),current=Math.min(page,pages)
 const visible=filtered.slice((current-1)*limit,current*limit)
 function tabs(names:string[],value:string,change:(v:string)=>void,cls:string){return <div className={cls}>{names.map(n=><button key={n} className={n===value?'active':''} onClick={()=>change(n)}>{n}</button>)}</div>}
 const check=(r:Item)=>manage&&<input aria-label={'选择 '+r.name} type="checkbox" disabled={!r.complete} checked={selected.includes(r.key)} onChange={e=>select(e.target.checked?[...selected,r.key]:selected.filter(s=>s!==r.key))}/>
 const pill=(r:Item)=><span className={'pill '+(r.complete?'green':'orange')}>{r.state}</span>
 const changeView=()=>{const v=view==='列表'?'卡片':'列表';setView(v);localStorage.setItem('r5-view',v)}
 return <>
 <div className="categoryTabs"><small>文件分类</small>{tabs(['全部','普通文件','应用文件','Server 备份'],category,cat,'tabs')}</div>
 <small>传输方向</small>{tabs(['全部记录','发送记录','接收记录'],direction,dir,'directionTabs')}
 <div className="card"><div className="row"><input className="search" aria-label="搜索文件" value={q} placeholder="搜索文件名或扩展名" onChange={e=>query(e.target.value)}/><button aria-expanded={filters} onClick={()=>open(!filters)}>筛选 {filters?'↑':'↓'}</button></div>
 {filters&&<><div className="filters">{choice('文件类型',kind,['全部',...Object.keys(groups),'其他'],setKind)}{choice('状态',status,Array.from(new Set(['全部','已完成','待接收','失败',status,...records.map(r=>r.state)])),state)}{choice('日期',date,['全部','今天','最近7天','自定义'],dateFilter)}{choice('排序',sort,['时间','文件名','大小'],order)}</div>
 {date==='自定义'&&<div className="row"><input type="date" aria-label="起始时间" value={start} onChange={e=>from(e.target.value)} max={end||undefined}/><input aria-label="结束时间" type="date" min={start||undefined} value={end} onChange={e=>to(e.target.value)}/></div>}
 <div className="row"><button onClick={()=>descending(!desc)}>{desc?'↓ 降序':'↑ 升序'}</button><span className="spacer"/><button onClick={()=>{setKind('全部');state('全部');dateFilter('全部');query('');order('时间');descending(true);from('');to('')}}>清除筛选</button></div></>}</div>
 <div className="row toolbar"><span className="muted">共 {filtered.length} 条记录 · {sort}{desc?'降序':'升序'}</span><span className="spacer"/><button onClick={changeView}>{view} ▾</button><button onClick={()=>{edit(!manage);select([])}}>{manage?'完成':'管理'}</button>
 {manage&&<><button onClick={()=>select(filtered.filter(r=>r.complete).map(r=>r.key))}>全选已结束</button><button disabled={!selected.length} onClick={()=>{if(confirm('从本机记录中移除选中项？本地文件、服务器记录和待确认任务将保留。')){remove(selected);select([])}}}>删除选中记录</button></>}</div>
 {!visible.length?<div className="card muted">没有符合筛选条件的文件</div>:view==='卡片'?visible.map(r=><div className="card row" key={r.key}>{check(r)}<div><h3>{r.name}</h3><small>{r.category} · {r.direction} · {r.peer} · {size(r.size)} · {when(r.time)}</small>{r.detail&&<p>{r.detail}</p>}</div><span className="spacer"/>{pill(r)}{r.action}</div>):<div className="card list"><table><thead><tr>{['文件名','分类','方向 / 设备','大小','日期','状态','操作'].map(t=><th key={t}>{t}</th>)}</tr></thead><tbody>{visible.map(r=><tr key={r.key}><td>{check(r)}{r.name}{r.detail&&<p className="muted">{r.detail}</p>}</td><td>{r.category}</td><td>{r.direction} · {r.peer}</td><td>{size(r.size)}</td><td>{when(r.time)}</td><td>{pill(r)}</td><td>{r.action}</td></tr>)}</tbody></table></div>}
 {filtered.length>0&&<div className="row toolbar"><button disabled={current===1} onClick={()=>goto(current-1)}>上一页</button>{current} / {pages}<button disabled={current===pages} onClick={()=>goto(current+1)}>下一页</button><select aria-label="每页条数" value={limit} onChange={e=>perPage(Number(e.target.value))}>{[10,20,50,100].map(n=><option value={n} key={n}>{n} 条</option>)}</select></div>}
 {ledger}
 </>
}
