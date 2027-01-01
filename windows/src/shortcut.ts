type Stroke = Pick<KeyboardEvent, 'key'|'code'|'repeat'|'ctrlKey'|'altKey'|'shiftKey'|'metaKey'|'isComposing'|'getModifierState'>
export function recordShortcut(e:Stroke, other:string):{value?:string,error?:string,cancel?:boolean} {
  if(e.repeat || e.isComposing || ['Control','Shift','Alt','Meta','AltGraph'].includes(e.key)) return {}
  if(e.key==='Escape') return {cancel:true}
  if(e.key==='Delete'||e.key==='Backspace') return {value:''}
  if(e.getModifierState('AltGraph')) return {error:'请使用左 Alt，避免与 AltGr 字符输入冲突'}
  const mods=[e.ctrlKey?'Ctrl':'',e.altKey?'Alt':'',e.shiftKey?'Shift':'',e.metaKey?'Win':''].filter(Boolean)
  const key=/^[a-z0-9]$/i.test(e.key)?e.key.toUpperCase():/^(Key[A-Z]|Digit[0-9])$/.test(e.code)?e.code.slice(-1):''
  if(!key || !(e.ctrlKey||e.altKey||e.metaKey)) return {error:'请使用 Ctrl、Alt 或 Win 配合字母或数字'}
  if(e.metaKey && ((!e.ctrlKey&&!e.altKey&&!e.shiftKey && /^[A-Z0-9]$/.test(key)) ||
      (e.shiftKey && !e.ctrlKey && !e.altKey && ['S','R'].includes(key))))
    return {error:'该组合可能由 Windows 保留，请更换快捷键'}
  const value=[...mods,key].join('+')
  const canonical=(s:string)=>s.toUpperCase().split('+').map(v=>v.trim()).sort().join('+')
  if(canonical(value)===canonical(other))return {error:'发送与网页取件的快捷键不能相同'}
  return {value}
}
