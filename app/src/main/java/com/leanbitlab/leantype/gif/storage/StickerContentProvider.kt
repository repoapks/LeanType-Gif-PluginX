package com.leanbitlab.leantype.gif.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.UriMatcher
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.FileNotFoundException

class StickerContentProvider : ContentProvider() {

    private var uriMatcher: UriMatcher? = null
    private var authority: String? = null

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        val auth = "${ctx.packageName}.stickercontentprovider"
        authority = auth
        uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(auth, METADATA, METADATA_CODE)
            addURI(auth, "$METADATA/*", METADATA_CODE_FOR_IDENTIFIER)
            addURI(auth, "$STICKERS/*", STICKERS_CODE)
            addURI(auth, "$STICKERS_ASSET/*/*", STICKER_ASSET_CODE)
        }
        Log.d(TAG, "Initialized with authority=$auth")
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val matcher = uriMatcher ?: return null
        val match = matcher.match(uri)
        Log.d(TAG, "query uri=$uri match=$match")
        return when (match) {
            METADATA_CODE -> {
                showProviderToast("WA query metadata (all)")
                getPackMetadataCursor(targetIdentifier = null)
            }
            METADATA_CODE_FOR_IDENTIFIER -> {
                val identifier = uri.lastPathSegment
                showProviderToast("WA query metadata: $identifier")
                getPackMetadataCursor(targetIdentifier = identifier)
            }
            STICKERS_CODE -> {
                val identifier = uri.pathSegments.getOrNull(1)
                showProviderToast("WA query stickers: $identifier")
                getStickersCursor(identifier)
            }
            else -> {
                Log.e(TAG, "Unknown query URI: $uri")
                showProviderToast("WA unknown URI: $uri")
                throw IllegalArgumentException("Unknown URI: $uri")
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val matcher = uriMatcher ?: return null
        if (matcher.match(uri) != STICKER_ASSET_CODE) {
            Log.e(TAG, "Unsupported openFile URI: $uri")
            showProviderToast("WA bad openFile URI")
            throw IllegalArgumentException("Unsupported URI for openFile: $uri")
        }
        val segments = uri.pathSegments
        val identifier = segments.getOrNull(1) ?: throw FileNotFoundException("Missing pack identifier")
        val fileName = segments.getOrNull(2) ?: throw FileNotFoundException("Missing sticker file name")
        val file = resolveStickerFile(identifier, fileName)
        if (file == null) {
            Log.e(TAG, "Sticker file not found for pack=$identifier file=$fileName")
            showProviderToast("Missing file: $fileName")
            throw FileNotFoundException("Sticker file not found: $fileName")
        }
        Log.d(TAG, "openFile pack=$identifier file=${file.name} size=${file.length()}")
        showProviderToast("WA openFile: ${file.name} (${file.length()}B)")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        val pfd = openFile(uri, mode) ?: return null
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun getType(uri: Uri): String? {
        val matcher = uriMatcher ?: return null
        val auth = authority ?: "${context?.packageName}.stickercontentprovider"
        return when (matcher.match(uri)) {
            METADATA_CODE, METADATA_CODE_FOR_IDENTIFIER -> "vnd.android.cursor.dir/vnd.$auth.$METADATA"
            STICKERS_CODE -> "vnd.android.cursor.dir/vnd.$auth.$STICKERS"
            STICKER_ASSET_CODE -> "image/webp"
            else -> null
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        throw UnsupportedOperationException("Insert is not supported")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("Delete is not supported")
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        throw UnsupportedOperationException("Update is not supported")
    }

    private fun showProviderToast(msg: String) {
        val ctx = context?.applicationContext ?: return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun getPackMetadataCursor(targetIdentifier: String?): Cursor {
        val ctx = context ?: return MatrixCursor(METADATA_COLUMNS, 0)
        val cursor = MatrixCursor(METADATA_COLUMNS)
        val allPacks = getWhatsAppCandidatePacks(ctx)
        val filtered = if (targetIdentifier != null) {
            allPacks.filter { it.identifier == targetIdentifier }
        } else {
            allPacks
        }

        Log.d(TAG, "getPackMetadataCursor target=$targetIdentifier matched=${filtered.size} total=${allPacks.size}")
        for (pack in filtered) {
            cursor.addRow(
                arrayOf(
                    pack.identifier,
                    pack.name,
                    pack.trayFile.name,
                    DEFAULT_PUBLISHER,
                    "",
                    "",
                    "",
                    "",
                    pack.imageDataVersion,
                    "0",
                    "0"
                )
            )
        }
        return cursor
    }

    private fun getStickersCursor(identifier: String?): Cursor {
        val ctx = context ?: return MatrixCursor(STICKER_COLUMNS, 0)
        val cursor = MatrixCursor(STICKER_COLUMNS)
        if (identifier == null) return cursor

        val pack = getWhatsAppCandidatePacks(ctx).firstOrNull { it.identifier == identifier }
        if (pack == null) {
            Log.e(TAG, "getStickersCursor pack not found for identifier=$identifier")
            showProviderToast("Pack not found: $identifier")
            return cursor
        }

        Log.d(TAG, "getStickersCursor pack=$identifier count=${pack.stickerFiles.size}")
        for (file in pack.stickerFiles) {
            cursor.addRow(
                arrayOf(
                    file.name,
                    EMPTY_EMOJIS_JSON
                )
            )
        }
        return cursor
    }

    private fun resolveStickerFile(identifier: String, fileName: String): File? {
        val ctx = context ?: return null
        val safeName = File(fileName).name
        if (safeName != fileName) return null
        val pack = getWhatsAppCandidatePacks(ctx).firstOrNull { it.identifier == identifier } ?: return null
        if (pack.trayFile.name == safeName && pack.trayFile.exists() && pack.trayFile.length() > 0L) {
            return pack.trayFile
        }
        return pack.stickerFiles.firstOrNull { it.name == safeName && it.exists() && it.length() > 0L }
    }

    private fun getWhatsAppCandidatePacks(ctx: Context): List<WhatsAppPackEntry> {
        return try {
            val registry = ThumbRegistry(ctx)
            val items = LocalMediaManager.getItems(ctx, registry)
            val packOrder = LocalMediaManager.getPackOrder(ctx)

            val grouped = LinkedHashMap<Pair<Int, String>, LinkedHashMap<String, File>>()
            for (item in items) {
                val extraPath = item.extra ?: continue
                val file = File(extraPath)
                if (!file.exists() || !file.isFile || file.length() <= 0L) continue
                if (!file.extension.equals("webp", ignoreCase = true)) continue
                val packName = LocalMediaManager.getPackName(file) ?: continue
                val key = item.kind to packName
                val filesByName = grouped.getOrPut(key) { LinkedHashMap() }
                filesByName.putIfAbsent(file.name, file)
            }

            val sortedKeys = grouped.keys.sortedWith { a, b ->
                if (a.first != b.first) {
                    a.first.compareTo(b.first)
                } else {
                    val idxA = packOrder.indexOf(a.second).let { if (it < 0) Int.MAX_VALUE else it }
                    val idxB = packOrder.indexOf(b.second).let { if (it < 0) Int.MAX_VALUE else it }
                    if (idxA != idxB) idxA.compareTo(idxB) else a.second.compareTo(b.second, ignoreCase = true)
                }
            }

            sortedKeys.mapNotNull { (kind, packName) ->
                val files = grouped[kind to packName]?.values?.toList().orEmpty()
                if (files.size !in MIN_WHATSAPP_STICKERS..MAX_WHATSAPP_STICKERS) return@mapNotNull null
                val versionHash = buildString {
                    append(files.size)
                    for (f in files) {
                        append(':').append(f.name).append(':').append(f.length()).append(':').append(f.lastModified())
                    }
                }.hashCode().toUInt().toString(16)

                WhatsAppPackEntry(
                    kind = kind,
                    name = packName,
                    identifier = buildPackIdentifier(kind, packName),
                    trayFile = files.first(),
                    stickerFiles = files,
                    imageDataVersion = versionHash
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to build WhatsApp sticker packs", e)
            showProviderToast("Pack build error: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private fun buildPackIdentifier(kind: Int, packName: String): String {
        val slug = packName.lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_', '-')
            .take(24)
            .ifEmpty { "pack" }
        val hash = "$kind:$packName".hashCode().toUInt().toString(16)
        return "lt_${kind}_${slug}_$hash"
    }

    private data class WhatsAppPackEntry(
        val kind: Int,
        val name: String,
        val identifier: String,
        val trayFile: File,
        val stickerFiles: List<File>,
        val imageDataVersion: String
    )

    companion object {
        private const val TAG = "StickerContentProvider"
        const val METADATA = "metadata"
        const val STICKERS = "stickers"
        const val STICKERS_ASSET = "stickers_asset"

        private const val METADATA_CODE = 1
        private const val METADATA_CODE_FOR_IDENTIFIER = 2
        private const val STICKERS_CODE = 3
        private const val STICKER_ASSET_CODE = 4

        private const val MIN_WHATSAPP_STICKERS = 3
        private const val MAX_WHATSAPP_STICKERS = 30
        private const val DEFAULT_PUBLISHER = "LeanType"
        private const val EMPTY_EMOJIS_JSON = "[]"

        private val METADATA_COLUMNS = arrayOf(
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_image_file_name",
            "sticker_pack_publisher",
            "sticker_pack_publisher_email",
            "sticker_pack_publisher_website",
            "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website",
            "image_data_version",
            "avoid_cache",
            "animated_sticker_pack"
        )

        private val STICKER_COLUMNS = arrayOf(
            "sticker_file_name",
            "sticker_emojis"
        )
    }
}
