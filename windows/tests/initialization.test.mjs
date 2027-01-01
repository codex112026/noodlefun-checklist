import {test} from 'node:test';
import assert from 'node:assert/strict';
import {directoryState, initializationReady, deniedIdentity, serverDenied, readEvidence, identityLabel} from '../src/initialization.ts';
test('both setup orders and pending approval',()=>{
  let id='unregistered', path='', usable=false;
  const ready=()=>initializationReady(id,directoryState(true,path,usable));
  assert.equal(ready(),false);
  path='Downloads';usable=true;assert.equal(ready(),false);
  id='pending';assert.equal(ready(),false);
  id='authorized';assert.equal(ready(),true);
  path='';usable=false;assert.equal(ready(),false);
  path='Downloads';usable=true;assert.equal(ready(),true);
});
test('directory lost or not yet checked, then repaired',()=>{
  assert.equal(directoryState(false,'Downloads',true),'checking');
  assert.equal(directoryState(true,'',false),'unset');
  assert.equal(directoryState(true,'Downloads',false),'unavailable');
  assert.equal(initializationReady('authorized','unavailable'),false);
  assert.equal(initializationReady('authorized','ready'),true);
});
test('server disconnect differs from credential refusal and never enables business',()=>{
  for(const id of ['checking','unregistered','pending','unreachable','notApproved','revoked','denied','mismatch']) {
    assert.equal(initializationReady(id,'ready'),false,id);
  }
  assert.equal(identityLabel.unreachable,'暂时无法连接服务器');
  assert.equal(deniedIdentity('pending'),'notApproved');
  assert.equal(deniedIdentity('authorized'),'revoked');
  assert.equal(deniedIdentity('unknown'),'denied');
  assert.ok(serverDenied(401,{error:'unauthorized'}));
  for (const [status,body] of [[401,null],[403,{error:'unauthorized'}],[503,null],[401,'Access denied']]) assert.equal(serverDenied(status,body),false);
});
test('last evidence only explains denial; unsupported or corrupt cache safely ignored',()=>{
  assert.deepEqual(readEvidence('{"proof":"pending","id":"A"}'),{proof:'pending',id:'A'});
  for(const val of [null,'','{','{"proof":"authorized","id":""}','{"proof":"unknown","id":"A"}'])assert.equal(readEvidence(val),null);
  assert.equal(initializationReady('checking','ready'),false);
});
