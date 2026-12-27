package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Local stand-in for the service, for debug builds only. scripts/bench.py drives it over adb.
 * It sees exactly the decoded pictures a peer would, and sends the same wire commands. */
class Bench : ContentProvider() {
    companion object { @Volatile internal var peer: BenchPeer? = null }
    // The content command starts a new process for every call, which takes a second here. A socket does not.
    override fun onCreate(): Boolean {
        kotlin.concurrent.thread(isDaemon = true) {
            val server = runCatching { android.net.LocalServerSocket("${context!!.packageName}.bench") }.getOrNull() ?: return@thread
            while (true) {
                val socket = server.accept()
                // Only adb: shell or root.
                if (socket.peerCredentials.uid !in setOf(0, 2000)) { socket.close(); continue }
                kotlin.concurrent.thread(isDaemon = true) {
                    socket.use {
                        val lines = it.inputStream.bufferedReader()
                        while (true) {
                            val ask = JSONObject(lines.readLine() ?: break)
                            it.outputStream.write((run(ask.getString("m"), ask.optJSONObject("a") ?: JSONObject()).toString() + "\n").toByteArray())
                        }
                    }
                }
            }
        }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val body = if (arg.isNullOrEmpty()) JSONObject() else JSONObject(String(Base64.decode(arg, Base64.DEFAULT)))
        return Bundle().apply { putString("r", Base64.encodeToString(run(method, body).toString().toByteArray(), Base64.NO_WRAP)) }
    }

    private fun run(method: String, body: JSONObject): JSONObject = try {
        when (method) {
            "arm" -> {
                peer?.close()
                val next = BenchPeer(context!!, body)
                peer = next
                SkydivePeer.loopback = next::answer
                val part = body.optInt("part")
                val hold = body.optLong("hold")
                SkydiveVideo.encoders = { org.webrtc.BenchEncoders.create(it, part, hold) }
                JSONObject().put("armed", true).put("controls", SkydiveWindows.instance != null)
            }
            "stop" -> { SkydiveForeground.active?.let { it.mainExecutor.execute { it.end() } }; peer?.close(); peer = null; JSONObject() }
            "state" -> (peer?.state() ?: JSONObject()).put("active", SkydiveForeground.active != null)
                .put("controls", SkydiveWindows.instance != null)
            "send" -> peer!!.commands(body)
            "event" -> { peer!!.text(body.toString()); JSONObject() }
            "stats" -> peer!!.stats()
            "colours" -> peer!!.colours(body.getJSONArray("at"))
            "script" -> peer!!.script(body)
            "watch" -> peer!!.watch(body)
            // A phone whose split screen has no bar that services can see.
            "blind" -> { SkydiveWindows.blindToBar = body.optBoolean("on"); JSONObject() }
            "main" -> peer!!.watchMain(body.optBoolean("on"))
            "burst" -> peer!!.burst(File(context!!.getExternalFilesDir(null), "burst"), body.optLong("ms", 3000))
            else -> error("unknown $method")
        }
    } catch (e: Throwable) { JSONObject().put("error", "${e.javaClass.simpleName} ${e.message}") }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = File(context!!.cacheDir, "bench.png")
        val picture = peer!!.picture()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(uri: Uri) = "image/png"
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

class BenchStart : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        @Suppress("DEPRECATION") startActivityForResult(
            if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else manager.createScreenCaptureIntent(), 1)
        // As the app does. Off to see what it saves.
        if (!intent.getBooleanExtra("cold", false)) SkydivePeer.prepare(this)
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result == RESULT_OK && data != null) startForegroundService(Intent(this, SkydiveForeground::class.java)
            .putExtra("projection", data).putExtra("task", ""))
        finish()
    }
}
