package org.viewq.view_q

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.work.*
import java.util.concurrent.TimeUnit

class FolderImport(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        val prefs = context.getSharedPreferences("folder-import", Context.MODE_PRIVATE)
        val folder = prefs.getString("tree", null) ?: return Result.success()
        val tree = Uri.parse(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.Document.COLUMN_DOCUMENT_ID
        val mime = DocumentsContract.Document.COLUMN_MIME_TYPE
        val modified = DocumentsContract.Document.COLUMN_LAST_MODIFIED
        return try {
            var skipped = 0
            LibraryStore(context).use { store ->
                context.contentResolver.query(children, arrayOf(doc, mime, modified), null, null, null)?.use { rows ->
                    val modifiedColumn = rows.getColumnIndex(modified)
                    while (rows.moveToNext() && !isStopped && prefs.getString("tree", null) == folder) {
                        if (!rows.getString(1).orEmpty().startsWith("image/")) continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                        val time = if (modifiedColumn >= 0 && !rows.isNull(modifiedColumn)) rows.getLong(modifiedColumn) else null
                        try { store.importDocument(uri, time) } catch (_: java.io.FileNotFoundException) { skipped++ }
                        catch (_: IllegalArgumentException) { skipped++ }
                    }
                } ?: error("Could not open the screenshots folder")
            }
            if (!isStopped && prefs.getString("tree", null) == folder) {
                prefs.edit().putLong("last_scan", System.currentTimeMillis())
                    .putInt("skipped", skipped).remove("scan_error").apply()
                OcrQueue.start(context)
            }
            Result.success()
        } catch (_: SecurityException) {
            if (prefs.getString("tree", null) == folder) prefs.edit().putString("scan_error", "permission").apply()
            Result.failure()
        } catch (_: Exception) {
            if (prefs.getString("tree", null) == folder) prefs.edit().putString("scan_error", "retry").apply()
            Result.retry()
        }
    }

    companion object {
        fun schedule(context: Context, replaceScan: Boolean = false): Operation {
            val manager = WorkManager.getInstance(context)
            val scan = manager.enqueueUniqueWork(
                "folder-scan",
                if (replaceScan) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<FolderImport>().build()
            )
            manager.enqueueUniquePeriodicWork("folder-periodic", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<FolderImport>(15, TimeUnit.MINUTES).build())
            return scan
        }

        private fun scanState(context: Context): String {
            val manager = WorkManager.getInstance(context)
            val manual = manager.getWorkInfosForUniqueWork("folder-scan").get().map { it.state }
            if (WorkInfo.State.RUNNING in manual || manager.getWorkInfosForUniqueWork("folder-periodic")
                    .get().any { it.state == WorkInfo.State.RUNNING }) return "running"
            return if (manual.any { !it.isFinished }) "queued" else "idle"
        }

        fun status(context: Context): Map<String, Any> {
            val prefs = context.getSharedPreferences("folder-import", Context.MODE_PRIVATE)
            val selected = prefs.getString("tree", null) ?: return mapOf("connected" to false)
            val uri = Uri.parse(selected)
            val granted = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            return mapOf(
                "connected" to true,
                "name" to DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':'),
                "scanState" to (if (granted) scanState(context) else "idle"),
                "lastScan" to prefs.getLong("last_scan", 0),
                "skipped" to prefs.getInt("skipped", 0),
                "error" to if (granted) prefs.getString("scan_error", "").orEmpty() else "permission"
            )
        }
    }
}
