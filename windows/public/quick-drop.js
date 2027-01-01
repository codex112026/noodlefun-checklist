window.drawTargets=({devices,cols,rows,offset})=>{
 const all=devices.map(d=>[d.name+' · '+(d.online?'在线':d.standby?'省电待机':'离线'),'']);
 if(devices.length>1)all.push(['所有链接设备','all']);
 all.push(['网页取件','web']);
 const grid=document.querySelector('main');
 grid.replaceChildren();
 grid.style.gridTemplateRows='repeat('+rows+',54px)';
 for (const [i,[title,style]] of all.slice(offset,offset+rows*cols).entries()){
   const box=document.createElement('div');box.dataset.index=String(offset+i);box.className=style;box.textContent=title;grid.append(box);
 }
 document.querySelector('header').textContent=offset?'↑ 拖到这里查看上一组':'HomeDrop · 拖入发送';
 document.querySelector('footer').textContent=all.length>offset+rows*cols?'↓ 拖到这里查看下一组':'Esc 取消';
};

window.highlightTarget=index=>document.querySelectorAll("main div").forEach(box=>box.classList.toggle("target",Number(box.dataset.index)===index));
