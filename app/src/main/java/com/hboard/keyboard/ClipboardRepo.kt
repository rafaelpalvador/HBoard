package com.hboard.keyboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class ClipItem(
    val id: Long,
    val text: String?,
    val imagePath: String?,
    val mime: String?,
    var time: Long,
    var pinned: Boolean,
) {
    val isImage get() = imagePath != null
}

/** Samsung-style clipboard history: every copy is kept, pinned items never expire. */
class ClipboardRepo private constructor(private val ctx: Context) {
    private val prefs = Prefs(ctx)
    private val file = File(ctx.filesDir, "clips.json")
    private val dir = File(ctx.filesDir, "clips").apply { mkdirs() }
    private val main = Handler(Looper.getMainLooper())
    val items = ArrayList<ClipItem>()
    private val listeners = ArrayList<() -> Unit>()
    /** Text or image URI we put on the clipboard ourselves (so pasting from history does not duplicate/reorder it). */
    var ignoreNext: String? = null
    @Volatile var ignoreNextUri: String? = null
    var lastCopyTime = 0L
    var lastSuggestedId = -1L
    private var lastId = 0L

    @Synchronized private fun nextId(): Long {
        val now = System.currentTimeMillis()
        lastId = if (now > lastId) now else lastId + 1
        return lastId
    }

    init { load() }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() { save(); listeners.toList().forEach { it() } }

    private fun load() {
        items.clear()
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getLong("id")
                if (id > lastId) lastId = id
                items += ClipItem(
                    id, o.optString("text").takeIf { o.has("text") },
                    o.optString("image").takeIf { o.has("image") }, o.optString("mime").takeIf { o.has("mime") },
                    o.getLong("time"), o.optBoolean("pinned"),
                )
            }
        } catch (_: Exception) {}
    }

    private fun save() {
        try {
            val arr = JSONArray()
            for (c in items) arr.put(JSONObject().apply {
                put("id", c.id); put("time", c.time); put("pinned", c.pinned)
                c.text?.let { put("text", it) }; c.imagePath?.let { put("image", it) }; c.mime?.let { put("mime", it) }
            })
            file.writeText(arr.toString())
        } catch (_: Exception) {}
    }

    /** Pinned first (in pin order), then most recent. */
    fun sorted(): List<ClipItem> = items.sortedWith(compareByDescending<ClipItem> { it.pinned }.thenByDescending { it.time })

    fun onSystemClip(cm: ClipboardManager, editorIsPassword: Boolean) {
        try { readSystemClip(cm, editorIsPassword) } catch (_: Exception) {}
    }

    private fun readSystemClip(cm: ClipboardManager, editorIsPassword: Boolean) {
        if (!prefs.clipEnabled) return
        val clip = try { cm.primaryClip } catch (_: Exception) { null } ?: return
        val desc = clip.description
        if (prefs.clipSkipSensitive) {
            if (editorIsPassword) return
            val extras: PersistableBundle? = desc?.extras
            if (extras != null && (extras.getBoolean("android.content.extra.IS_SENSITIVE"))) return
        }
        if (clip.itemCount == 0) return
        val item = clip.getItemAt(0)
        val uri = item.uri
        val mime = if (desc != null && desc.mimeTypeCount > 0) desc.getMimeType(0) else null
        if (uri != null && prefs.clipImages && (mime?.startsWith("image/") == true || ctx.contentResolver.getType(uri)?.startsWith("image/") == true)) {
            if (uri.toString() == ignoreNextUri) { ignoreNextUri = null; return }
            Thread { addImage(uri) }.start()
            return
        }
        val text = item.text?.toString() ?: try { item.coerceToText(ctx)?.toString() } catch (_: Exception) { null } ?: return
        if (text.isBlank()) return
        if (text == ignoreNext) { ignoreNext = null; return }
        addText(text)
    }

    fun addText(text: String) {
        val now = System.currentTimeMillis()
        val existing = items.firstOrNull { it.text == text }
        if (existing != null) existing.time = now
        else items += ClipItem(nextId(), text, null, "text/plain", now, false)
        lastCopyTime = now
        enforce()
        changed()
    }

    private fun addImage(uri: Uri) {
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return
            val bmp = input.use { BitmapFactory.decodeStream(it) } ?: return
            val id = nextId()
            val f = File(dir, "clip_$id.png")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            main.post {
                val now = System.currentTimeMillis()
                items += ClipItem(id, null, f.path, "image/png", now, false)
                lastCopyTime = now
                enforce(); changed()
            }
        } catch (_: Throwable) {}
    }

    fun enforce() {
        val now = System.currentTimeMillis()
        val expire = prefs.clipExpireHours
        val removed = ArrayList<ClipItem>()
        if (expire > 0) items.filter { !it.pinned && now - it.time > expire * 3600_000L }.forEach { removed += it }
        val unpinned = items.filter { !it.pinned && it !in removed }.sortedByDescending { it.time }
        if (unpinned.size > prefs.clipMax) removed += unpinned.drop(prefs.clipMax)
        for (r in removed) { items.remove(r); r.imagePath?.let { File(it).delete() } }
    }

    fun togglePin(ids: Collection<Long>) {
        val targets = items.filter { it.id in ids }
        val pin = targets.any { !it.pinned }
        targets.forEach { it.pinned = pin }
        changed()
    }

    fun delete(ids: Collection<Long>) {
        val r = items.filter { it.id in ids }
        r.forEach { items.remove(it); it.imagePath?.let { p -> File(p).delete() } }
        changed()
    }

    fun clearUnpinned() {
        val r = items.filter { !it.pinned }
        r.forEach { items.remove(it); it.imagePath?.let { p -> File(p).delete() } }
        changed()
    }

    fun clearAll() {
        items.forEach { it.imagePath?.let { p -> File(p).delete() } }
        items.clear(); changed()
    }

    /** Put an item back on the system clipboard (used for images when the app can't take rich content). */
    fun copyToSystem(cm: ClipboardManager, item: ClipItem, uri: Uri?) {
        if (item.text != null) {
            ignoreNext = item.text
            cm.setPrimaryClip(ClipData.newPlainText("HBoard", item.text))
        } else if (uri != null) {
            ignoreNextUri = uri.toString()
            cm.setPrimaryClip(ClipData.newUri(ctx.contentResolver, "HBoard", uri))
        }
    }

    companion object {
        @Volatile private var inst: ClipboardRepo? = null
        fun get(ctx: Context) = inst ?: synchronized(this) { inst ?: ClipboardRepo(ctx.applicationContext).also { inst = it } }
    }
}

