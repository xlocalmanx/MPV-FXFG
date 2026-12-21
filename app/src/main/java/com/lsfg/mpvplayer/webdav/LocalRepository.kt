package com.lsfg.mpvplayer.webdav

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.lsfg.mpvplayer.data.MediaEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lists local media through the Storage Access Framework (DocumentsProvider). */
object LocalRepository {

    suspend fun list(context: Context, treeUriStr: String, documentUriStr: String): List<MediaEntry> =
        withContext(Dispatchers.IO) {
            val treeUri = Uri.parse(treeUriStr)
            val documentUri = Uri.parse(documentUriStr)
            val docId = if (documentUriStr == treeUriStr) {
                DocumentsContract.getTreeDocumentId(treeUri)
            } else {
                DocumentsContract.getDocumentId(documentUri)
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            val out = ArrayList<MediaEntry>()
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    val id = c.getString(idIdx) ?: continue
                    val name = c.getString(nameIdx) ?: id.substringAfterLast('/')
                    val mime = c.getString(mimeIdx) ?: ""
                    val size = c.getLong(sizeIdx)
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    out.add(
                        MediaEntry(
                            name = name,
                            url = childUri.toString(),
                            isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                            size = size,
                        ),
                    )
                }
            }
            out
        }
}
