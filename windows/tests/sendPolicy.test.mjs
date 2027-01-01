import {test} from 'node:test';
import assert from 'node:assert/strict';
import {businessAllowed,routeVerified,revalidateTargets} from '../src/sendPolicy.ts';
const d=(deviceId,linked=false,online=true,linkedToMe=false)=>({deviceId,name:deviceId,platform:'windows',online,isSelf:deviceId==='self',linked,linkedToMe});
const self=d('self');
test('zero outgoing only after verified self; incoming is independent',()=>{
 assert.deepEqual(routeVerified([self,d('incoming',false,true,true)],'self'),{kind:'web'});
});
test('one offline outgoing is eligible',()=>{
 const offline=d('off',true,false);
 assert.deepEqual(routeVerified([self,offline],'self'),{kind:'device',device:offline});
});
test('many outgoing; force web never includes devices',()=>{
 const a=d('a',true),b=d('b',true,false);
 assert.deepEqual(routeVerified([self,a,b],'self'),{kind:'choose',devices:[a,b]});
 assert.deepEqual(routeVerified([self,a,b],'self',true),{kind:'web'});
});
test('absent/invalid registry, wrong identity, or duplicate does not imply zero',()=>{
 for (const v of [undefined,null,[],[d('a',true)],[self,self],[self,{...d('a'),linked:'false'}],[{...self,isSelf:false}]])
   assert.throws(()=>routeVerified(v,'self'));
 assert.throws(()=>routeVerified([self],'other'));
});
test('revalidate chosen peers; revoke or invalid targets reject without fallback',()=>{
 const a=d('a',true),b=d('b',true,false);
 assert.deepEqual(revalidateTargets([self,a,b,d('c',true)],'self',['b','a']),[b,a]);
 for(const ids of [[],['a','a'],['self'],['unlinked'],['a','b']]){
   const devices=ids.length===2&&ids[1]==='b'?[self,a,d('b')]:[self,a,b];
   assert.throws(()=>revalidateTargets(devices,'self',ids));
 }
});

test("business gate requires all three conditions",()=>{
 for(const dir of [false,true]) for(const registered of [false,true]) for(const verified of [false,true]) assert.equal(businessAllowed(dir,registered,verified),dir&&registered&&verified);
});
