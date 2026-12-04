package com.leanbitlab.leantype.gif.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.leanbitlab.leantype.gif.GifItem
import java.io.File
import java.io.FileNotFoundException

class StickerContentProvider : ContentProvider() {

    private var uriMatcher: UriMatcher? = null

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        val authority = "${ctx.packageName}.stickercontentprovider"
        uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(authority, METADATA, METADATA_CODE)
            addURI(authority, "$METADATA/*", METADATA_CODE_FOR_IDENTIFIER)
            addURI(authority, "$STICKERS/*", STICKERS_CODE)
            addURI(authority, "$STICKERS_ASSET/*/*", STICKER_ASSET_CODE)
        }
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
        return when (matcher.match(uri)) {
            METADATA_CODE -> getPackMetadataCursor(targetIdentifier = null)
            METADATA_CODE_FOR_IDENTIFIER -> {
                val identifier = uri.lastPathSegment
                getPackMetadataCursor(targetIdentifier = identifier)
            }
            STICKERS_CODE -> {
                val identifier = uri.pathSegments.getOrNull(1)
                getStickersCursor(identifier)
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val matcher = uriMatcher ?: return null
        if (matcher.match(uri) != STICKER_ASSET_CODE) {
            throw IllegalArgumentException("Unsupported URI for openFile: $uri")
        }
        val segments = uri.pathSegments
        val identifier = segments.getOrNull(1) ?: throw FileNotFoundException("Missing pack identifier")
        val fileName = segments.getOrNull(2) ?: throw FileNotFoundException("Missing sticker file name")
        val file = resolveStickerFile(identifier, fileName)
            ?: throw FileNotFoundException("Sticker file not found: $fileName")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        val pfd = openFile(uri, mode) ?: return null
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun getType(uri: Uri): String? {
        val matcher = uriMatcher ?: return null
        return when (matcher.match(uri)) {
            METADATA_CODE, METADATA_CODE_FOR_IDENTIFIER -> "vnd.android.cursor.dir/vnd.${context?.packageName}.stickercontentprovider.$METADATA"
            STICKERS_CODE -> "vnd.android.cursor.dir/vnd.${context?.packageName}.stickercontentprovider.$STICKERS"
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

    private fun getPackMetadataCursor(targetIdentifier: String?): Cursor {
        val ctx = context ?: return MatrixCursor(METADATA_COLUMNS, 0)
        val cursor = MatrixCursor(METADATA_COLUMNS)
        val allPacks = getWhatsAppCandidatePacks(ctx)
        val filtered = if (targetIdentifier != null) {
            allPacks.filter { it.identifier == targetIdentifier }
        } else {
            allPacks
        }

        for (pack in filtered) {
            cursor.addRow(
                arrayOf(
                    pack.identifier,
                    pack.name,
                    pack.trayFile.name,
                    "",
                    "",
                    "",
                    "",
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

        val pack = getWhatsAppCandidatePacks(ctx).firstOrNull { it.identifier == identifier } ?: return cursor
        for (file in pack.stickerFiles) {
            cursor.addRow(
                arrayOf(
                    file.name,
                    EMPTY_EMOJIS_JSON,
                    "",
                    ""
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
        if (pack.trayFile.name == safeName && pack.trayFile.exists()) {
            return pack.trayFile
        }
        return pack.stickerFiles.firstOrNull { it.name == safeName && it.exists() }
    }

    private fun getWhatsAppCandidatePacks(ctx: android.content.Context): List<WhatsAppPackEntry> {
        val registry = ThumbRegistry(ctx)
        val items = LocalMediaManager.getItems(ctx, registry)
        val packOrder = LocalMediaManager.getPackOrder(ctx)

        val grouped = LinkedHashMap<Pair<Int, String>, MutableList<File>>()
        for (item in items) {
            val packName = item.extra?.let { LocalMediaManager.getPackName(File(it)) } ?: continue
            val file = item.extra?.let(::File) ?: continue
            if (!file.exists() || !file.extension.equals("webp", ignoreCase = true)) continue
            val key = item.kind to packName
            grouped.getOrPut(key) { ArrayList() }.add(file)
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

        return sortedKeys.mapNotNull { (kind, packName) ->
            val files = grouped[kind to packName].orEmpty()
            if (files.size !in 3..30) return@mapNotNull null
            WhatsAppPackEntry(
                kind = kind,
                name = packName,
                identifier = buildPackIdentifier(kind, packName),
                trayFile = files.first(),
                stickerFiles = files
            )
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
        val stickerFiles: List<File>
    )

    companion object {
        const val METADATA = "metadata"
        const val STICKERS = "stickers"
        const val STICKERS_ASSET = "stickers_asset"

        private const val METADATA_CODE = 1
        private const val METADATA_CODE_FOR_IDENTIFIER = 2
        private const val STICKERS_CODE = 3
        private const val STICKER_ASSET_CODE = 4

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
            "image_data_version"
        )

        private val STICKER_COLUMNS = arrayOf(
            "sticker_file_name",
            "sticker_emojis",
            "sticker_accessibility_text",
            "sticker_animation_duration_ms"
        )
    }
}
