package edu.swun.aci.app.ui.campus.ecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import edu.swun.aci.campus.ecard.ECARD_MAX_CUSTOM_FACES
import edu.swun.aci.campus.ecard.ECARD_TARGET_HEIGHT
import edu.swun.aci.campus.ecard.ECARD_TARGET_WIDTH
import edu.swun.aci.campus.ecard.EcardCardFaceSelection
import edu.swun.aci.campus.ecard.appendCustomFaceFilename
import edu.swun.aci.campus.ecard.computeCropRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

private const val ECARD_PREFS = "ecard_prefs"
private const val KEY_SELECTED_FACE = "selected_card_face"
private const val KEY_CUSTOM_FACES = "custom_card_faces"
private const val FACES_DIR_NAME = "ecard_faces"
private const val MAX_DECODE_DIMENSION = 2048

/**
 * 一卡通自定义卡面本机持久化与位图 IO 边界。
 *
 * - 仅写入 App 私有目录 `context.filesDir/ecard_faces/`，绝不上传、不申请存储权限。
 * - 偏好键：`selected_card_face`（`preset:<id>` 或 `custom:<filename>`）。
 * - 若自定义文件丢失或损坏，读取时自动安全回退默认「经典民大红」。
 */
class EcardCardFaceStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(ECARD_PREFS, Context.MODE_PRIVATE)
    private val facesDir = File(appContext.filesDir, FACES_DIR_NAME).apply { mkdirs() }

    /** 读取当前已选卡面；若指向的自定义文件不存在则安全回退默认。 */
    fun loadSelection(): EcardCardFaceSelection {
        val raw = prefs.getString(KEY_SELECTED_FACE, null)
        val parsed = EcardCardFaceSelection.parse(raw)
        if (parsed is EcardCardFaceSelection.Custom) {
            val file = fileFor(parsed.filename)
            if (file == null || !file.isFile || file.length() <= 0L) {
                prefs.edit().putString(KEY_SELECTED_FACE, EcardCardFaceSelection.DEFAULT.toPrefValue()).apply()
                return EcardCardFaceSelection.DEFAULT
            }
        }
        return parsed
    }

    /** 保存选中卡面。 */
    fun saveSelection(selection: EcardCardFaceSelection) {
        prefs.edit().putString(KEY_SELECTED_FACE, selection.toPrefValue()).apply()
    }

    /** 读取仍存在的自定义卡面文件名列表（按最近添加优先）。 */
    fun listCustomFaces(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_FACES, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        val existing = raw.split(',')
            .map { it.trim() }
            .filter { EcardCardFaceSelection.isSafeFilename(it) }
            .filter { name ->
                val f = fileFor(name)
                f != null && f.isFile && f.length() > 0L
            }
        if (existing.joinToString(",") != raw) {
            prefs.edit().putString(KEY_CUSTOM_FACES, existing.joinToString(",")).apply()
        }
        return existing
    }

    /** 删除单张自定义卡面；若当前正选中它，自动回退默认「经典民大红」。 */
    fun deleteCustomFace(filename: String): EcardCardFaceSelection {
        if (EcardCardFaceSelection.isSafeFilename(filename)) {
            fileFor(filename)?.delete()
        }
        val remaining = listCustomFaces().filter { it != filename }
        prefs.edit().putString(KEY_CUSTOM_FACES, remaining.joinToString(",")).apply()

        val current = loadSelection()
        return if (current is EcardCardFaceSelection.Custom && current.filename == filename) {
            saveSelection(EcardCardFaceSelection.DEFAULT)
            EcardCardFaceSelection.DEFAULT
        } else {
            current
        }
    }

    /** 异步解码指定自定义卡面位图，失败或缺失返回 `null`。 */
    suspend fun loadCustomBitmap(filename: String): Bitmap? = withContext(Dispatchers.IO) {
        val file = fileFor(filename) ?: return@withContext null
        if (!file.isFile || file.length() <= 0L) return@withContext null
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    ECARD_TARGET_WIDTH,
                    ECARD_TARGET_HEIGHT,
                )
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    /** 从系统选择器返回的 [Uri] 异步安全解码一份用于裁切预览的位图。 */
    suspend fun decodePreviewBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    MAX_DECODE_DIMENSION,
                    MAX_DECODE_DIMENSION,
                )
            }
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.getOrNull()
    }

    /** 按 `1536 × 969` 裁切并压缩写入私有目录，超出上限自动淘汰最早一张。 */
    suspend fun saveCroppedFace(
        source: Bitmap,
        scale: Float,
        offsetXFraction: Float,
        offsetYFraction: Float,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val crop = computeCropRect(
                srcWidth = source.width,
                srcHeight = source.height,
                scale = scale,
                offsetXFraction = offsetXFraction,
                offsetYFraction = offsetYFraction,
            )
            val cropped = Bitmap.createBitmap(
                source,
                crop.left,
                crop.top,
                crop.width,
                crop.height,
            )
            val outW = minOf(crop.width, ECARD_TARGET_WIDTH)
            val outH = minOf(crop.height, ECARD_TARGET_HEIGHT)
            val output = if (cropped.width != outW || cropped.height != outH) {
                Bitmap.createScaledBitmap(cropped, outW, outH, true).also {
                    if (cropped !== source && cropped !== it) cropped.recycle()
                }
            } else {
                cropped
            }

            facesDir.mkdirs()
            val filename = "face_${System.currentTimeMillis()}.jpg"
            val dest = File(facesDir, filename)
            FileOutputStream(dest).use { fos ->
                if (!output.compress(Bitmap.CompressFormat.JPEG, 90, fos)) {
                    throw IllegalStateException("图片压缩写入失败")
                }
            }
            if (output !== source) output.recycle()

            val (kept, evicted) = appendCustomFaceFilename(
                existing = listCustomFaces(),
                newFilename = filename,
                maxCount = ECARD_MAX_CUSTOM_FACES,
            )
            evicted.forEach { oldName -> fileFor(oldName)?.delete() }
            prefs.edit()
                .putString(KEY_CUSTOM_FACES, kept.joinToString(","))
                .putString(KEY_SELECTED_FACE, "${EcardCardFaceSelection.CUSTOM_PREFIX}$filename")
                .apply()
            filename
        }
    }

    private fun fileFor(filename: String): File? {
        if (!EcardCardFaceSelection.isSafeFilename(filename)) return null
        return File(facesDir, filename)
    }

    private fun calculateInSampleSize(
        width: Int,
        height: Int,
        reqWidth: Int,
        reqHeight: Int,
    ): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            var halfH = height / 2
            var halfW = width / 2
            while (halfH / inSampleSize >= reqHeight && halfW / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }
}
