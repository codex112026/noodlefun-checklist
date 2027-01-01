import {test} from 'node:test'
import assert from 'node:assert/strict'
import {recordShortcut} from '../src/shortcut.ts'
const press=(key,extras={},other='')=>recordShortcut({key,code:'',ctrlKey:true,altKey:true,getModifierState:()=>false,...extras},other)
test('modifiers and main key normalize',()=>{
 assert.equal(press('h').value,'Ctrl+Alt+H')
 assert.equal(press('W',{altKey:false,shiftKey:true}).value,'Ctrl+Shift+W')
 assert.equal(press('2',{ctrlKey:false}).value,'Alt+2')
})
test('keyboard layouts, AltGr and IME',()=>{
 assert.equal(press('z',{code:'KeyY'}).value,'Ctrl+Alt+Z')
 assert.equal(press('ж',{code:'KeyF'}).value,'Ctrl+Alt+F')
 assert.equal(press('!',{code:'Digit1',shiftKey:true}).value,'Ctrl+Alt+Shift+1')
 assert.ok(press('@',{getModifierState:()=>true}).error)
 assert.deepEqual(press('Process',{isComposing:true}),{})
})
test('cancel and clear',()=>{
 assert.ok(press('Escape').cancel)
 for(const key of ['Delete','Backspace'])assert.equal(press(key).value,'')
})
test('ignore repeats and incomplete modifiers',()=>{
 assert.deepEqual(press('h',{repeat:true}),{})
 assert.deepEqual(press('Control'),{})
})
test('conflicts, invalid and reserved',()=>{
 assert.ok(press('h',{},'Alt + CTRL + h').error)
 assert.ok(press('h',{ctrlKey:false,altKey:false,shiftKey:true}).error)
 assert.ok(press('F2').error)
 assert.ok(press('l',{ctrlKey:false,altKey:false,metaKey:true}).error)
})
