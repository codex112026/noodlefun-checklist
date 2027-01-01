package com.lotus.homedrop

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast

/** Opens the receive folder (or a received file) in the phone's own Files app. */
object FolderOpener {
    const val EXTRA_TREE = "com.lotus.homedrop.extra.TREE"
    const val EXTRA_FILE_DOC_ID = "com.lotus.homedrop.extra.FILE_DOC_ID"

    private fun launch(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    fun document(tree:String,id:String):Uri {
        if(tree==NormalDownloads.MARKER){
            if(android.os.Build.VERSION.SDK_INT<29)error("请授权普通文件目录")
            return NormalDownloads.uri(id)
        }
        return DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree),id)
    }

    /** Queries the saved URI, never a reconstructed filesystem path. */
    fun inspect(context: Context, tree: String, id: String): String? {
        val cr = context.contentResolver
        val root = Uri.parse(tree)
        val revoked = "目录授权失效，请重新授权"
        val missing = "文件不存在或已被删除"
        return try {
            if (tree != NormalDownloads.MARKER &&
                cr.persistedUriPermissions.none { it.uri == root && it.isReadPermission }) return revoked
            // A provider can return stale metadata. Require a readable handle.
            val input = cr.openInputStream(document(tree, id)) ?: return missing
            input.close()
            null
        } catch (_: java.io.FileNotFoundException) {
            missing
        } catch (_: SecurityException) {
            // DocumentsProvider enforces tree membership before opening a file. A deleted
            // child can therefore fail with SecurityException even under a valid grant.
            if (tree == NormalDownloads.MARKER) return "文件已删除或无权访问"
            if (runCatching { Spaces.granted(context, root) }.isSuccess) missing
            else "目录无法访问，请检查存储设备或重新授权"
        } catch (_: Exception) {
            "无法访问文件，请检查存储设备"
        }
    }

    /** Shows the folder's contents. Falls back to a file browser that starts inside the folder. */
    fun openFolder(context: Context, treeUriString: String, fileId:String?=null): Boolean {
        if(treeUriString==NormalDownloads.MARKER){
            Toast.makeText(context,"请在下载中打开 HomeDrop / Files",Toast.LENGTH_LONG).show()
            return launch(context,Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)) ||
                launch(context,Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"))
        }
        val tree = Uri.parse(treeUriString)
        val authority = tree.authority ?: return false
        val docId = try {
            DocumentsContract.getTreeDocumentId(tree)
        } catch (e: Exception) {
            return false
        }
        val parent=if(fileId==null)null else runCatching{
            val ids=DocumentsContract.findDocumentPath(context.contentResolver,document(treeUriString,fileId))?.path
            ids?.takeIf{it.size>=2&&it.last()==fileId&&it.first()==docId}?.dropLast(1)?.last()
        }.getOrNull()
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree,parent?:docId)
        if(parent==null&&fileId!=null)Toast.makeText(context,"系统未提供父目录，已尝试打开接收目录",Toast.LENGTH_SHORT).show()
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR)
        if (launch(context, view)) return true
        val browse = Intent(Intent.ACTION_GET_CONTENT)
            .setType("*/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, folder)
        return launch(context, browse)
    }

    /** Opens one received file with whatever app handles its type. */
    fun openFile(context: Context, treeUriString: String, fileDocId: String): Boolean {
        val uri = try {
            document(treeUriString,fileDocId)
        } catch (e: Exception) {
            return false
        }
        val type = try {
            context.contentResolver.getType(uri)
        } catch (e: Exception) {
            null
        } ?: "*/*"
        return launch(context, Intent(Intent.ACTION_VIEW).setDataAndType(uri, type))
    }
}

/**
 * Invisible stepping stone for notification taps: opens the folder (or the file) and finishes.
 * If the phone has no app that can show it, the user lands in HomeDrop instead of nowhere.
 */
class OpenFolderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tree = intent.getStringExtra(FolderOpener.EXTRA_TREE) ?: ""
        val fileDocId = intent.getStringExtra(FolderOpener.EXTRA_FILE_DOC_ID)
        var opened = false
        if (tree.isNotBlank()) {
            opened = if (fileDocId != null) {
                FolderOpener.openFile(this, tree, fileDocId) || FolderOpener.openFolder(this, tree)
            } else {
                FolderOpener.openFolder(this, tree)
            }
        }
        if (!opened) {
            Toast.makeText(this, "无法直接打开文件夹，请在文件管理器里查看你选的接收文件夹", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
