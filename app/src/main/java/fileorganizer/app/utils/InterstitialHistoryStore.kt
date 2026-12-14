package fileorganizer.app.utils

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException

/** App-scoped, ordered IO. No file names, identifiers or ad objects are retained. */
internal class InterstitialHistoryStore(private val app: Context) {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val file by lazy { AtomicFile(File(app.noBackupFilesDir, "interstitial-history-v1")) }

    val restored = io.async {
        val boot = runCatching {
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        val saved = try {
            DataInputStream(file.openRead()).use {
                InterstitialPolicy.History(it.readInt(), it.readInt(), it.readLong(), it.readBoolean())
            }
        } catch (_: FileNotFoundException) {
            InterstitialPolicy.History()
        } catch (e: Exception) {
            Log.w("AdHistory", "Could not restore interstitial timing", e)
            InterstitialPolicy.History()
        }
        val policy = InterstitialPolicy(saved, boot, SystemClock.elapsedRealtime())
        if (policy.history != saved) write(policy.history)
        policy
    }

    fun save(snapshot: InterstitialPolicy.History) = io.async { write(snapshot) }

    private fun write(snapshot: InterstitialPolicy.History): Boolean {
        try {
            val stream = file.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.writeInt(snapshot.successes)
                out.writeInt(snapshot.boot)
                out.writeLong(snapshot.lastAdMs)
                out.writeBoolean(snapshot.interrupted)
                out.flush()
                file.finishWrite(stream)
                return true
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        } catch (e: Exception) {
            // Losing frequency history must never turn a completed file operation into a failure.
            Log.w("AdHistory", "Could not save interstitial timing", e)
            return false
        }
    }
}
