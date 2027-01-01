// One owned hit surface, independent of WebView2's lazily created child windows.
// An owned popup avoids the manifest dependency of layered WS_CHILD windows.
// Registration and teardown run on the same Tauri UI thread.
use super::*;
use std::{cell::Cell, os::windows::ffi::OsStringExt, path::PathBuf};
use windows::Win32::System::{Ole::*, SystemServices::MODIFIERKEYS_FLAGS};
use windows_core::{implement, Ref};

thread_local! { static SURFACE: Cell<Option<(HWND,HWND)>> = const { Cell::new(None) }; }

pub(super) fn hide() {
    if let Some((owner,h))=SURFACE.with(Cell::get) {
        if owner==h {return}
        unsafe { let _=ShowWindow(h,SW_HIDE); }
    }
}

pub(super) fn detach() {
    if let Some((owner,h)) = SURFACE.with(Cell::take) {
        unsafe {
            if IsWindow(Some(h)).as_bool() {
                let _ = RevokeDragDrop(h);
                if owner!=h {let _ = DestroyWindow(h);}
            }
            OleUninitialize();
        }
    }
}

pub(super) unsafe fn attach(w:&tauri::WebviewWindow) -> Result<(),(&'static str,windows_core::Error,Option<u32>)> {
    let owner = w.hwnd().map_err(|_| ("owner",windows_core::Error::from(E_FAIL),None))?;
    if !IsWindowVisible(owner).as_bool() { hide(); return Ok(()) }
    let mut bounds = RECT::default();
    GetWindowRect(owner,&mut bounds).map_err(|e|("bounds",e,None))?;
    if let Some((old,h))=SURFACE.with(Cell::get) {
        if old!=owner || !IsWindow(Some(h)).as_bool() {detach();}
    }
    let hwnd = if let Some((_,h))=SURFACE.with(Cell::get) {
        h
    } else {
        OleInitialize(None).map_err(|e|("OleInitialize",e,None))?;
        // SS_NOTIFY makes STATIC hit-testable. Alpha zero passes input through.
        let created = CreateWindowExW(WS_EX_LAYERED | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW,
            windows::core::w!("STATIC"), None, WS_POPUP | WINDOW_STYLE(0x100),
            bounds.left,bounds.top,1,1,Some(owner),None,None,None);
        // Publish only successfully registered handles. OLE retains the target.
        let register = |h:HWND| {
            let target:IDropTarget = Target {
                app:w.app_handle().clone(), hwnd:h, valid:Cell::new(false), over:Cell::new(false)
            }.into();
            RegisterDragDrop(h,&target)
        };
        let popup = created.map_err(|e|("CreateWindowExW",e)).and_then(|h| {
            let result=SetLayeredWindowAttributes(h,COLORREF(0),1,LWA_ALPHA)
                .map_err(|e|("layer",e))
                .and_then(|_|register(h).map_err(|e|("RegisterDragDrop",e)));
            if result.is_err() {let _=DestroyWindow(h);}
            result.map(|_|h)
        });
        let h=match popup {
            Ok(h)=>h,
            Err((stage,first))=>{
                // Register on the existing host only if free. Never revoke a WebView2 target.
                diagnostic(if first.code()==E_ACCESSDENIED {"popup-denied"} else {"popup-unavailable"});
                if let Err(second)=register(owner) {
                    OleUninitialize();
                    return Err((stage,first,Some(second.code().0 as u32)))
                }
                diagnostic("ole-host-fallback");
                owner
            }
        };
        SURFACE.with(|s| s.set(Some((owner,h))));
        diagnostic(if IsUserAnAdmin().as_bool() {"ole-ready-elevated-check-integrity"} else {"ole-ready"});
        h
    };
    if hwnd==owner {return Ok(())}
    SetWindowPos(hwnd,Some(HWND_TOPMOST),bounds.left,bounds.top,
        bounds.right-bounds.left,bounds.bottom-bounds.top,SWP_NOACTIVATE|SWP_SHOWWINDOW)
        .map_err(|e|("SetWindowPos",e,None))
}

#[implement(IDropTarget)]
struct Target {
    app:tauri::AppHandle,
    hwnd:HWND,
    valid:Cell<bool>,
    over:Cell<bool>,
}

// Explorer can supply CF_HDROP even when its shell item array is unavailable.
// The storage medium belongs to IDataObject. Do not call DragFinish on it.
unsafe fn explorer_paths(data:&IDataObject) -> Option<Vec<PathBuf>> {
    let format=FORMATETC {
        cfFormat:CF_HDROP.0, dwAspect:DVASPECT_CONTENT.0 as u32, lindex:-1,
        tymed:TYMED_HGLOBAL.0 as u32, ..Default::default()
    };
    let mut medium=data.GetData(&format).ok()?;
    let result=(|| {
        if medium.tymed!=format.tymed {return None}
        let h=HDROP(medium.u.hGlobal.0);
        if h.0.is_null() {return None}
        let count=DragQueryFileW(h,u32::MAX,None);
        if count==0 {return None}
        let mut files=Vec::new();
        for index in 0..count {
            let len=DragQueryFileW(h,index,None);
            if len==0 || len>32767 {return None}
            let mut buf=vec![0u16;len as usize+1];
            if DragQueryFileW(h,index,Some(&mut buf))!=len {return None}
            let path=PathBuf::from(std::ffi::OsString::from_wide(&buf[..len as usize]));
            if !path.is_absolute(){return None}
            files.push(path);
        }
        Some(files)
    })();
    ReleaseStgMedium(&mut medium);
    result
}

fn paths(data:Ref<'_,IDataObject>) -> Option<Vec<PathBuf>> {
    unsafe {
        let object=data.as_ref()?;
        if let Some(files)=explorer_paths(object) {return Some(files)}
        let items:IShellItemArray=SHCreateShellItemArrayFromDataObject(object).ok()?;
        let count=items.GetCount().ok()?;
        if count==0 {return None}
        let mut files=Vec::new();
        for index in 0..count {
            let raw=items.GetItemAt(index).ok()?.GetDisplayName(SIGDN_FILESYSPATH).ok()?;
            let path=PathBuf::from(std::ffi::OsString::from_wide(raw.as_wide()));
            CoTaskMemFree(Some(raw.0 as _));
            if !path.is_absolute() {return None}
            files.push(path);
        }
        Some(files)
    }
}

impl Target {
    fn update(&self, pt:&POINTL, effect:*mut DROPEFFECT, files:Option<&[PathBuf]>) {
        let Some(effect)=(unsafe {effect.as_mut()}) else {return};
        let allowed=effect.0 & DROPEFFECT_COPY.0 != 0;
        *effect=DROPEFFECT_NONE;
        let mut r=RECT::default();
        if !allowed || !self.valid.get() || unsafe {GetWindowRect(self.hwnd,&mut r)}.is_err() {
            clear_highlight(&self.app);
            return
        }
        if dispatch_drop(&self.app,(pt.x-r.left) as f64,(pt.y-r.top) as f64,files) {
            *effect=DROPEFFECT_COPY;
        }
    }
}

impl IDropTarget_Impl for Target_Impl {
    fn DragEnter(&self,data:Ref<'_,IDataObject>,_:MODIFIERKEYS_FLAGS,pt:&POINTL,e:*mut DROPEFFECT)->windows_core::Result<()> {
        ENTERED.store(true,Ordering::SeqCst);
        self.over.set(false);
        self.valid.set(paths(data).is_some());
        diagnostic(if self.valid.get() {"enter-files"} else {"enter-unsupported"});
        self.update(pt,e,None);
        Ok(())
    }
    fn DragOver(&self,_:MODIFIERKEYS_FLAGS,pt:&POINTL,e:*mut DROPEFFECT)->windows_core::Result<()> {
        if !self.over.replace(true) {diagnostic("over");}
        self.update(pt,e,None);
        Ok(())
    }
    fn DragLeave(&self)->windows_core::Result<()> {
        self.valid.set(false);
        clear_highlight(&self.app);
        diagnostic("leave");
        Ok(())
    }
    fn Drop(&self,data:Ref<'_,IDataObject>,_:MODIFIERKEYS_FLAGS,pt:&POINTL,e:*mut DROPEFFECT)->windows_core::Result<()> {
        diagnostic("drop");
        let files=paths(data);
        self.valid.set(files.is_some());
        if files.is_none() {diagnostic("drop-invalid-paths")}
        self.update(pt,e,files.as_deref());
        self.over.set(false);
        clear_highlight(&self.app);
        self.valid.set(false);
        Ok(())
    }
}
