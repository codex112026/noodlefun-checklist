/** Server R5 devices/me returns 200 pending/approved and a common 401 unauthorized.
 * Cached proof is scoped to the credential and is never sufficient to enable business. */
export type Proof = "unknown" | "pending" | "authorized";
export type IdentityState = "checking" | "unregistered" | "pending" | "authorized" | "notApproved" | "revoked" | "denied" | "unreachable" | "mismatch";
export type DirectoryState = "checking" | "unset" | "unavailable" | "ready";
export const identityLabel: Record<IdentityState,string> = {
  checking:"正在核实设备身份", unregistered:"尚未注册，请先完成设备注册",
  pending:"等待管理员授权", authorized:"设备已注册并获授权",
  notApproved:"设备授权未通过或凭证已失效", revoked:"设备授权已失效",
  denied:"设备凭证无效或未获授权", unreachable:"暂时无法连接服务器",
  mismatch:"服务器返回的身份与本机原设备不符"
};
export const directoryLabel: Record<DirectoryState,string> = {
  checking:"正在检查普通文件接收目录", unset:"请设置普通文件接收目录",
  unavailable:"请重新设置接收目录", ready:"普通文件接收目录有效"
};
export function deniedIdentity(previous:Proof):IdentityState {
  return previous==="pending"?"notApproved":previous==="authorized"?"revoked":"denied";
}
export function directoryState(checked:boolean,path:string,usable:boolean):DirectoryState {
  return !checked?"checking":!path.trim()?"unset":usable?"ready":"unavailable";
}
export function initializationReady(identity:IdentityState,directory:DirectoryState):boolean {
  return identity==="authorized" && directory==="ready";
}
export function serverDenied(status:number,body:unknown):boolean {
  return status===401 && !!body && typeof body==="object" && (body as {error?:unknown}).error==="unauthorized";
}
export type Evidence = {proof:Proof; id:string};
export function readEvidence(raw:string|null):Evidence|null {
  try {
    const v=JSON.parse(raw||"null");
    return v && (v.proof==="pending"||v.proof==="authorized") && typeof v.id==="string" && v.id.trim()?{proof:v.proof,id:v.id}:null;
  }catch{return null}
}
