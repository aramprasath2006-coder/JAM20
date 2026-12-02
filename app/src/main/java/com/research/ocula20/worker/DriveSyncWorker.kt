package com.research.ocula20.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.research.ocula20.data.UsageLogRepository
import com.research.ocula20.prefs.Jam20Preferences
import java.net.HttpURLConnection
import java.net.URL

class DriveSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val authPrefs = applicationContext.getSharedPreferences("jam20_drive_auth", Context.MODE_PRIVATE)
        val accessToken = authPrefs.getString("drive_access_token", null) ?: return Result.success()

        val prefs = Jam20Preferences(applicationContext)
        val repo = UsageLogRepository(applicationContext, prefs.participantId)
        val files = listOf(repo.writeDailyAnalyticsCsv(), repo.getBreakLogCsvFile())

        return try {
            for (csvFile in files) {
                if (!csvFile.exists()) continue
                uploadCsvMultipart(accessToken, csvFile.name, csvFile.readText())
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun uploadCsvMultipart(accessToken: String, fileName: String, content: String) {
        val boundary = "jam20_android_${System.currentTimeMillis()}"
        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }

        val body = "--$boundary\r\n" +
            "Content-Type: application/json; charset=UTF-8\r\n\r\n" +
            "{\"name\":\"$fileName\",\"mimeType\":\"text/csv\"}\r\n" +
            "--$boundary\r\n" +
            "Content-Type: text/csv; charset=UTF-8\r\n\r\n" +
            content + "\r\n" +
            "--$boundary--"

        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        conn.responseCode
        conn.disconnect()
    }
}
