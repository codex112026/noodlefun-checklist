package com.lotus.homedrop

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.annotation.RequiresApi
import java.util.UUID

/** A scoped, app-created Downloads destination. Never grants access to other downloads. */
internal object NormalDownloads {
    const val MARKER = "homedrop:normal-downloads-v1"
    const val DIRECTORY = "Download/HomeDrop/Files"
    fun conflicts(tree:Uri): Boolean {
        if(tree.toString()==MARKER)return true
        if(tree.authority!="com.android.externalstorage.documents") return false
        return overlaps("primary:"+DIRECTORY,DocumentsContract.getTreeDocumentId(tree))
    }
    fun mounted()=Build.VERSION.SDK_INT>=29 && Environment.getExternalStorageState()==Environment.MEDIA_MOUNTED

    @RequiresApi(29)
    fun insert(cr:ContentResolver,name:String):LocalDoc {
        check(mounted())
        val values=ContentValues().apply{
            put(MediaStore.MediaColumns.DISPLAY_NAME,segment(name))
            put(MediaStore.MediaColumns.RELATIVE_PATH,DIRECTORY+"/")
            put(MediaStore.MediaColumns.MIME_TYPE,android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.',"").lowercase())?:"application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING,1)
        }
        val uri=checkNotNull(cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),values))
        try {
            val actual=checkNotNull(cr.query(uri,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)).use {
                check(it.moveToFirst() && it.getString(1).trimEnd('/')==DIRECTORY)
                segment(it.getString(0))
            }
            return LocalDoc(uri.toString(),actual,false)
        }catch(e:Exception){runCatching{cr.delete(uri,null,null)};throw e}
    }
    @RequiresApi(29)
    fun uri(id:String):Uri {
        val u=Uri.parse(id)
        val n=checkNotNull(u.lastPathSegment?.toLongOrNull())
        require(u==android.content.ContentUris.withAppendedId(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),n))
        return u
    }
    @RequiresApi(29)
    fun publish(cr:ContentResolver,u:Uri){
        val pending=checkNotNull(cr.query(u,arrayOf(MediaStore.MediaColumns.IS_PENDING,MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)).use{
            check(it.moveToFirst() && it.getString(1).trimEnd('/')==DIRECTORY)
            it.getInt(0)!=0
        }
        if(pending)check(cr.update(u,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)==1)
    }
    @RequiresApi(29)
    fun probe(c:Context){
        val cr=c.contentResolver
        val u=uri(insert(cr,"HomeDrop-check-"+UUID.randomUUID()+".bin").id)
        try{
            checkNotNull(cr.openOutputStream(u,"w")).use{it.write(1)}
            checkNotNull(cr.openInputStream(u)).use{check(it.read()==1)}
        }finally{check(cr.delete(u,null,null)==1)}
    }
}
